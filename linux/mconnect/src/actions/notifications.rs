use crate::config::{Config, ContextRule};
use crate::protocol::WireMessage;
use serde_json::json;
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::{broadcast, Mutex};
use tokio::task::JoinHandle;
use tracing::{debug, info, warn};

const DBUS_BACKOFF_INITIAL: Duration = Duration::from_secs(2);
const DBUS_BACKOFF_MAX: Duration = Duration::from_secs(30);
const NOTIFICATIONS_BUS_NAME: &str = "org.freedesktop.Notifications";
const PAIRING_ACTION_ACCEPT: &str = "accept";
const PAIRING_ACTION_REJECT: &str = "reject";

fn next_dbus_backoff(current: Duration) -> Duration {
    current.saturating_mul(2).min(DBUS_BACKOFF_MAX)
}

#[zbus::proxy(
    default_service = "org.freedesktop.Notifications",
    default_path = "/org/freedesktop/Notifications",
    interface = "org.freedesktop.Notifications"
)]
trait Notifications {
    fn notify(
        &self,
        app_name: &str,
        replaces_id: u32,
        app_icon: &str,
        summary: &str,
        body: &str,
        actions: &[&str],
        hints: &std::collections::HashMap<&str, zbus::zvariant::Value<'_>>,
        expire_timeout: i32,
    ) -> zbus::Result<u32>;

    fn close_notification(&self, id: u32) -> zbus::Result<()>;

    #[zbus(signal)]
    fn action_invoked(&self, id: u32, action_key: &str) -> zbus::Result<()>;

    #[zbus(signal)]
    fn notification_closed(&self, id: u32, reason: u32) -> zbus::Result<()>;
}

#[derive(Default)]
pub struct NotificationRouter {
    pub key_to_desktop_id: HashMap<String, u32>,
    pub desktop_id_to_key: HashMap<u32, (String, String)>, // (key, package_name)
    pub ignored_packages: HashSet<String>,
    pub context_rules: Vec<ContextRule>,
    pub timeout_ms: i32,
    pub event_tx: Option<broadcast::Sender<WireMessage>>,
    pub config_path: Option<PathBuf>,
}

/// Owns notification routing maps and the shared `zbus::Connection` (no global singletons).
#[derive(Default)]
pub struct NotificationService {
    router: Mutex<NotificationRouter>,
    // Separate lock so D-Bus connection establishment never blocks router state reads/writes.
    dbus_conn: Mutex<Option<zbus::Connection>>,
}

impl NotificationService {
    pub fn new() -> Self {
        Self::default()
    }

    async fn get_or_connect_session_bus(&self) -> Result<zbus::Connection, String> {
        let mut guard = self.dbus_conn.lock().await;
        if let Some(conn) = guard.as_ref() {
            return Ok(conn.clone());
        }
        let conn = zbus::Connection::session()
            .await
            .map_err(|e| format!("D-Bus session bus unavailable: {e}"))?;
        *guard = Some(conn.clone());
        Ok(conn)
    }

    async fn clear_cached_session_bus(&self) {
        let mut guard = self.dbus_conn.lock().await;
        *guard = None;
    }

    async fn get_notifications_proxy(&self) -> Result<NotificationsProxy<'static>, String> {
        let conn = self.get_or_connect_session_bus().await?;
        match NotificationsProxy::new(&conn).await {
            Ok(proxy) => Ok(proxy),
            Err(first_err) => {
                self.clear_cached_session_bus().await;
                let fresh = self.get_or_connect_session_bus().await?;
                NotificationsProxy::new(&fresh)
                    .await
                    .map_err(|_| format!("Notifications proxy unavailable: {first_err}"))
            }
        }
    }
}

fn persist_ignored_package_sync(path: &std::path::Path, package_name: &str) -> Result<(), String> {
    let pkg = package_name.to_string();
    Config::update_file(path, move |cfg| {
        if !cfg
            .notifications
            .ignored_packages
            .iter()
            .any(|existing| existing == &pkg)
        {
            cfg.notifications.ignored_packages.push(pkg);
        }
    })
    .map_err(|e| e.to_string())
}

async fn persist_ignored_package(config_path: Option<PathBuf>, package_name: String) {
    let Some(path) = config_path else {
        return;
    };
    let res = tokio::task::spawn_blocking(move || persist_ignored_package_sync(&path, &package_name))
        .await;
    match res {
        Ok(Ok(())) => debug!("Persisted muted notification package to config.toml"),
        Ok(Err(e)) => warn!(error = %e, "Failed to persist muted notification package"),
        Err(e) => warn!(error = %e, "Join error persisting muted notification package"),
    }
}

pub fn matching_desktop_app_ids(rules: &[ContextRule], package_name: &str) -> Vec<String> {
    let mut app_ids = Vec::new();
    for rule in rules {
        if rule.android_package == package_name {
            for app_id in &rule.desktop_app_ids {
                if !app_ids.iter().any(|existing: &String| existing.eq_ignore_ascii_case(app_id)) {
                    app_ids.push(app_id.clone());
                }
            }
        }
    }
    app_ids
}

impl NotificationService {
    /// Initialize notification router with configuration, config persistence path,
    /// and wire event broadcaster. Returns the supervised D-Bus listener task handle.
    pub async fn init(
        self: &Arc<Self>,
        ignored_packages: &[String],
        context_rules: &[ContextRule],
        timeout_ms: i32,
        event_tx: broadcast::Sender<WireMessage>,
        config_path: Option<PathBuf>,
    ) -> JoinHandle<()> {
        let mut router = self.router.lock().await;
        router.ignored_packages.clear();
        for pkg in ignored_packages {
            router.ignored_packages.insert(pkg.clone());
        }
        router.ignored_packages.insert("dev.desx".to_string());
        router.context_rules = context_rules.to_vec();
        router.timeout_ms = timeout_ms;
        router.event_tx = Some(event_tx);
        router.config_path = config_path;

        info!(
            ignored_count = router.ignored_packages.len(),
            context_rule_count = router.context_rules.len(),
            timeout_ms = timeout_ms,
            "Notification router initialized"
        );
        drop(router);

        let svc = Arc::clone(self);
        tokio::spawn(async move {
            svc.run_dbus_supervisor().await;
        })
    }

    async fn run_dbus_supervisor(&self) {
        let mut backoff = DBUS_BACKOFF_INITIAL;

        loop {
            match self.run_dbus_signal_listener().await {
                Ok(should_reset_backoff) => {
                    if should_reset_backoff {
                        backoff = DBUS_BACKOFF_INITIAL;
                    }
                }
                Err(e) => {
                    warn!(error = %e, retry_in_secs = backoff.as_secs(), "Notification D-Bus listener disconnected");
                    self.clear_cached_session_bus().await;
                }
            }

            tokio::time::sleep(backoff).await;
            backoff = next_dbus_backoff(backoff);
        }
    }

    async fn run_dbus_signal_listener(&self) -> Result<bool, Box<dyn std::error::Error + Send + Sync>> {
        use futures_util::StreamExt;

        let connection = self
            .get_or_connect_session_bus()
            .await
            .map_err(std::io::Error::other)?;

        let dbus_proxy = zbus::fdo::DBusProxy::new(&connection).await?;
        let mut owner_stream = dbus_proxy
            .receive_name_owner_changed_with_args(&[(0, NOTIFICATIONS_BUS_NAME)])
            .await?;

        let mut proxy = NotificationsProxy::new(&connection).await?;
        let mut action_stream = proxy.receive_action_invoked().await?;
        let mut close_stream = proxy.receive_notification_closed().await?;

        info!("Listening for desktop notification actions and closures on shared D-Bus connection");

        loop {
            tokio::select! {
                owner_opt = owner_stream.next() => {
                    let Some(signal) = owner_opt else {
                        self.clear_cached_session_bus().await;
                        return Err("D-Bus NameOwnerChanged stream ended".into());
                    };
                    if let Ok(args) = signal.args() {
                        if args.new_owner().is_some() {
                            info!("Notification daemon owner changed; re-subscribing to D-Bus signals");
                            proxy = NotificationsProxy::new(&connection).await?;
                            action_stream = proxy.receive_action_invoked().await?;
                            close_stream = proxy.receive_notification_closed().await?;
                        } else {
                            debug!("Notification daemon left session bus; awaiting restart");
                        }
                    }
                }
                action_opt = action_stream.next() => {
                    let Some(signal) = action_opt else {
                        self.clear_cached_session_bus().await;
                        return Ok(true);
                    };
                    if let Ok(args) = signal.args() {
                        let id = args.id;
                        let action = args.action_key;
                        debug!(id = id, action = action, "Desktop notification action invoked");

                        let (maybe_target, maybe_tx, config_path) = {
                            let router = self.router.lock().await;
                            (
                                router.desktop_id_to_key.get(&id).cloned(),
                                router.event_tx.clone(),
                                router.config_path.clone(),
                            )
                        };

                        if let (Some((key, pkg)), Some(tx)) = (maybe_target, maybe_tx) {
                            match action {
                                "dismiss" => {
                                    info!(key = %key, "User clicked 'Dismiss on Phone'");
                                    let _ = tx.send(WireMessage::event("notification_dismiss", json!({ "key": key })));
                                    let _ = proxy.close_notification(id).await;
                                }
                                "mute" => {
                                    info!(pkg = %pkg, "User clicked 'Mute App' on desktop");
                                    self.router.lock().await.ignored_packages.insert(pkg.clone());
                                    persist_ignored_package(config_path, pkg.clone()).await;
                                    let _ = tx.send(WireMessage::event("notification_block_package", json!({ "package_name": pkg })));
                                    let _ = proxy.close_notification(id).await;
                                }
                                _ => {}
                            }
                        }
                    }
                }
                close_opt = close_stream.next() => {
                    let Some(signal) = close_opt else {
                        self.clear_cached_session_bus().await;
                        return Ok(true);
                    };
                    if let Ok(args) = signal.args() {
                        let id = args.id;
                        let reason = args.reason;
                        debug!(id = id, reason = reason, "Desktop notification closed");

                        if reason == 2 {
                            let (maybe_target, maybe_tx) = {
                                let mut router = self.router.lock().await;
                                let target = router.desktop_id_to_key.remove(&id);
                                if let Some((ref key, _)) = target {
                                    router.key_to_desktop_id.remove(key);
                                }
                                (target, router.event_tx.clone())
                            };

                            if let (Some((key, _)), Some(tx)) = (maybe_target, maybe_tx) {
                                debug!(key = %key, "Notification dismissed by user on desktop");
                                let _ = tx.send(WireMessage::event("notification_dismiss", json!({ "key": key })));
                            }
                        } else {
                            let mut router = self.router.lock().await;
                            if let Some((key, _)) = router.desktop_id_to_key.remove(&id) {
                                router.key_to_desktop_id.remove(&key);
                            }
                        }
                    }
                }
            }
        }
    }
}

pub const MAX_NOTIF_KEY_BYTES: usize = 512;
pub const MAX_NOTIF_PACKAGE_CHARS: usize = 128;
pub const MAX_NOTIF_APP_NAME_CHARS: usize = 128;
pub const MAX_NOTIF_TITLE_CHARS: usize = 256;
pub const MAX_NOTIF_SUBTEXT_CHARS: usize = 256;
pub const MAX_NOTIF_BODY_CHARS: usize = 2048;

/// Truncates a string to at most `max_chars` Unicode scalar values without splitting UTF-8.
pub fn truncate_utf8_chars(s: &str, max_chars: usize) -> &str {
    match s.char_indices().nth(max_chars) {
        Some((byte_idx, _)) => &s[..byte_idx],
        None => s,
    }
}

fn validate_notification_key(params: &serde_json::Value) -> Result<&str, String> {
    let key = params
        .get("key")
        .and_then(|v| v.as_str())
        .ok_or_else(|| "Missing 'key' parameter".to_string())?;
    if key.is_empty() || key.len() > MAX_NOTIF_KEY_BYTES {
        return Err(format!(
            "Invalid 'key' length ({} bytes; expected 1..={})",
            key.len(),
            MAX_NOTIF_KEY_BYTES
        ));
    }
    Ok(key)
}

/// Dispatches an incoming notification posted on Android
impl NotificationService {
    /// Post a forwarded Android notification to the desktop notification daemon via D-Bus.
    pub async fn post_notification(&self, params: &serde_json::Value) -> Result<String, String> {
        let key = validate_notification_key(params)?;
        let package_name = params
            .get("package_name")
            .and_then(|v| v.as_str())
            .map(|s| truncate_utf8_chars(s, MAX_NOTIF_PACKAGE_CHARS))
            .unwrap_or("unknown");
        let app_name = params
            .get("app_name")
            .and_then(|v| v.as_str())
            .map(|s| truncate_utf8_chars(s, MAX_NOTIF_APP_NAME_CHARS))
            .unwrap_or("Android App");
        let title = params
            .get("title")
            .and_then(|v| v.as_str())
            .map(|s| truncate_utf8_chars(s, MAX_NOTIF_TITLE_CHARS))
            .unwrap_or("");
        let body = params
            .get("body")
            .and_then(|v| v.as_str())
            .map(|s| truncate_utf8_chars(s, MAX_NOTIF_BODY_CHARS))
            .unwrap_or("");
        let subtext = params
            .get("subtext")
            .and_then(|v| v.as_str())
            .map(|s| truncate_utf8_chars(s, MAX_NOTIF_SUBTEXT_CHARS));

        let (is_ignored, matched_app_ids, replaces_id, timeout_ms) = {
            let router = self.router.lock().await;
            let is_ignored =
                router.ignored_packages.contains(package_name) || package_name == "dev.desx";
            let matched_app_ids = matching_desktop_app_ids(&router.context_rules, package_name);
            let replaces_id = router.key_to_desktop_id.get(key).copied().unwrap_or(0);
            let timeout_ms = router.timeout_ms;
            (is_ignored, matched_app_ids, replaces_id, timeout_ms)
        };

        if is_ignored {
            debug!(package = %package_name, "Notification ignored by package filter");
            return Ok("ignored".to_string());
        }

        if !matched_app_ids.is_empty()
            && crate::actions::context::is_desktop_app_open(&matched_app_ids).await
        {
            info!(
                key = %key,
                package = %package_name,
                ?matched_app_ids,
                "Notification suppressed: matching desktop app is open"
            );

            let stale_desktop_id = {
                let mut router = self.router.lock().await;
                router.key_to_desktop_id.remove(key).inspect(|id| {
                    router.desktop_id_to_key.remove(id);
                })
            };

            if let Some(desktop_id) = stale_desktop_id {
                if let Ok(proxy) = self.get_notifications_proxy().await {
                    let _ = proxy.close_notification(desktop_id).await;
                }
            }

            return Ok("suppressed:context".to_string());
        }

        let proxy = self.get_notifications_proxy().await?;

        let summary = if title.is_empty() {
            app_name.to_string()
        } else {
            format!("{}: {}", app_name, title)
        };

        let formatted_body = match subtext {
            Some(sub) if !sub.is_empty() && !body.is_empty() => format!("{}\n{}", sub, body),
            Some(sub) if !sub.is_empty() => sub.to_string(),
            _ => body.to_string(),
        };

        let actions = ["dismiss", "Dismiss on Phone", "mute", "Mute App"];
        let hints = HashMap::new();

        let app_icon = match package_name {
            pkg if pkg.contains("whatsapp") => "whatsapp",
            pkg if pkg.contains("discord") => "discord",
            pkg if pkg.contains("slack") => "slack",
            pkg if pkg.contains("telegram") => "telegram",
            pkg if pkg.contains("signal") => "signal",
            pkg if pkg.contains("mail") || pkg.contains("gm") => "mail-client",
            pkg if pkg.contains("message") || pkg.contains("sms") => "chat",
            _ => "dialog-information",
        };

        let new_desktop_id = proxy
            .notify(
                "MConnect",
                replaces_id,
                app_icon,
                &summary,
                &formatted_body,
                &actions,
                &hints,
                timeout_ms,
            )
            .await
            .map_err(|e| format!("Failed to send desktop notification: {}", e))?;

        {
            let mut router = self.router.lock().await;
            router.key_to_desktop_id.insert(key.to_string(), new_desktop_id);
            router
                .desktop_id_to_key
                .insert(new_desktop_id, (key.to_string(), package_name.to_string()));
        }

        info!(
            key = %key,
            app = %app_name,
            desktop_id = new_desktop_id,
            "Notification posted to desktop"
        );

        Ok(format!("displayed:{}", new_desktop_id))
    }

    /// Closes a desktop notification when swiped away or cleared on Android.
    pub async fn remove_notification(&self, params: &serde_json::Value) -> Result<String, String> {
        let key = validate_notification_key(params)?;

        let maybe_desktop_id = {
            let mut router = self.router.lock().await;
            if let Some(id) = router.key_to_desktop_id.remove(key) {
                router.desktop_id_to_key.remove(&id);
                Some(id)
            } else {
                None
            }
        };

        if let Some(desktop_id) = maybe_desktop_id {
            if let Ok(proxy) = self.get_notifications_proxy().await {
                let _ = proxy.close_notification(desktop_id).await;
                info!(key = %key, desktop_id = desktop_id, "Notification closed on desktop");
                return Ok("closed".to_string());
            }
        }

        Ok("not_found".to_string())
    }

    /// Cleanup tracking maps when the last client disconnects.
    pub async fn reconcile_client_disconnect(&self) {
        let mut router = self.router.lock().await;
        router.key_to_desktop_id.clear();
        router.desktop_id_to_key.clear();
        debug!("Cleared notification routing table on client disconnect");
    }

    /// Spawns an interactive desktop notification with Accept/Reject buttons for pairing.
    pub fn spawn_pairing_notification(
        self: &Arc<Self>,
        request_id: String,
        device_name: String,
        client_ip: String,
        timeout_secs: u64,
        decision_tx: tokio::sync::oneshot::Sender<bool>,
    ) -> tokio::sync::oneshot::Sender<()> {
        let (close_tx, close_rx) = tokio::sync::oneshot::channel::<()>();
        let svc = Arc::clone(self);

        tokio::spawn(async move {
            if let Err(e) = svc
                .run_pairing_notification(
                    &request_id,
                    &device_name,
                    &client_ip,
                    timeout_secs,
                    decision_tx,
                    close_rx,
                )
                .await
            {
                warn!(request_id = %request_id, error = %e, "Interactive pairing notification failed");
            }
        });

        close_tx
    }

    async fn run_pairing_notification(
        &self,
        request_id: &str,
        device_name: &str,
        client_ip: &str,
        timeout_secs: u64,
        decision_tx: tokio::sync::oneshot::Sender<bool>,
        mut close_rx: tokio::sync::oneshot::Receiver<()>,
    ) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
        use futures_util::StreamExt;

        let proxy = self
            .get_notifications_proxy()
            .await
            .map_err(std::io::Error::other)?;

    // Subscribe before Notify so rapid clicks cannot race signal registration.
    let mut action_stream = proxy.receive_action_invoked().await?;
    let mut close_stream = proxy.receive_notification_closed().await?;

    let body = format!("'{}' ({}) wants to pair with this computer.", device_name, client_ip);
    let actions = [
        PAIRING_ACTION_ACCEPT,
        "Accept",
        PAIRING_ACTION_REJECT,
        "Reject",
    ];
    let mut hints = HashMap::new();
    hints.insert("urgency", zbus::zvariant::Value::from(1u8));

    let expire_ms = (timeout_secs.min((i32::MAX / 1000) as u64) as i32) * 1000;

    let notif_id = proxy
        .notify(
            "MConnect",
            0,
            "preferences-desktop-remote",
            "MConnect: Pairing Request",
            &body,
            &actions,
            &hints,
            expire_ms,
        )
        .await?;

    info!(
        request_id = %request_id,
        notif_id = notif_id,
        device = %device_name,
        "Displayed interactive pairing request notification"
    );

    let mut decision_tx = Some(decision_tx);

    loop {
        tokio::select! {
            _ = &mut close_rx => {
                let _ = proxy.close_notification(notif_id).await;
                break;
            }
            Some(signal) = action_stream.next() => {
                if let Ok(args) = signal.args() {
                    if args.id == notif_id {
                        let decision = match args.action_key {
                            PAIRING_ACTION_ACCEPT => Some(true),
                            PAIRING_ACTION_REJECT => Some(false),
                            _ => None,
                        };
                        if let Some(approved) = decision {
                            info!(
                                request_id = %request_id,
                                approved = approved,
                                "Pairing notification action clicked"
                            );
                            if let Some(tx) = decision_tx.take() {
                                let _ = tx.send(approved);
                            }
                            let _ = proxy.close_notification(notif_id).await;
                            break;
                        }
                    }
                }
            }
            Some(signal) = close_stream.next() => {
                if let Ok(args) = signal.args() {
                    if args.id == notif_id {
                        debug!(request_id = %request_id, reason = args.reason, "Pairing notification closed");
                        break;
                    }
                }
            }
            else => break,
        }
    }

    Ok(())
}

}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn test_notification_routing_map_state() {
        let mut router = NotificationRouter::default();
        router.key_to_desktop_id.insert("key1".to_string(), 101);
        router
            .desktop_id_to_key
            .insert(101, ("key1".to_string(), "com.test".to_string()));

        assert_eq!(router.key_to_desktop_id.get("key1"), Some(&101));
        assert_eq!(
            router.desktop_id_to_key.get(&101),
            Some(&("key1".to_string(), "com.test".to_string()))
        );

        router.key_to_desktop_id.remove("key1");
        router.desktop_id_to_key.remove(&101);

        assert_eq!(router.key_to_desktop_id.get("key1"), None);
        assert_eq!(router.desktop_id_to_key.get(&101), None);
    }

    #[tokio::test]
    async fn test_package_filter_check() {
        let mut router = NotificationRouter::default();
        router.ignored_packages.insert("com.annoying.app".to_string());
        router.ignored_packages.insert("dev.desx".to_string());

        assert!(router.ignored_packages.contains("com.annoying.app"));
        assert!(router.ignored_packages.contains("dev.desx"));
        assert!(!router.ignored_packages.contains("com.whatsapp"));
    }

    #[tokio::test]
    async fn test_post_notification_missing_key() {
        let svc = NotificationService::new();
        let params = json!({
            "package_name": "com.test",
            "title": "Hello"
        });
        let res = svc.post_notification(&params).await;
        assert!(res.is_err());
        assert_eq!(res.unwrap_err(), "Missing 'key' parameter");
    }

    #[tokio::test]
    async fn test_remove_notification_missing_key() {
        let svc = NotificationService::new();
        let params = json!({});
        let res = svc.remove_notification(&params).await;
        assert!(res.is_err());
        assert_eq!(res.unwrap_err(), "Missing 'key' parameter");
    }

    #[test]
    fn test_matching_desktop_app_ids() {
        let rules = vec![
            ContextRule {
                android_package: "com.whatsapp".to_string(),
                desktop_app_ids: vec!["zapfast".to_string()],
            },
            ContextRule {
                android_package: "com.whatsapp".to_string(),
                desktop_app_ids: vec!["ZapFast".to_string(), "whatsapp-desktop".to_string()],
            },
        ];

        assert_eq!(
            matching_desktop_app_ids(&rules, "com.whatsapp"),
            vec!["zapfast".to_string(), "whatsapp-desktop".to_string()]
        );
        assert!(matching_desktop_app_ids(&rules, "org.telegram.messenger").is_empty());
    }

    #[test]
    fn test_truncate_utf8_chars_preserves_multibyte() {
        assert_eq!(truncate_utf8_chars("hello", 10), "hello");
        assert_eq!(truncate_utf8_chars("hello", 3), "hel");
        assert_eq!(truncate_utf8_chars("a😀b🚀c", 3), "a😀b");
        assert_eq!(truncate_utf8_chars("नमस्ते", 2), "नम");
    }

    #[tokio::test]
    async fn test_post_and_remove_notification_reject_invalid_key() {
        let svc = NotificationService::new();
        let oversized = "k".repeat(MAX_NOTIF_KEY_BYTES + 1);
        for bad_key in ["", oversized.as_str()] {
            let post_err = svc.post_notification(&json!({ "key": bad_key }))
                .await
                .expect_err("invalid key must be rejected");
            assert!(post_err.contains("Invalid 'key' length"));

            let remove_err = svc.remove_notification(&json!({ "key": bad_key }))
                .await
                .expect_err("invalid key must be rejected");
            assert!(remove_err.contains("Invalid 'key' length"));
        }
    }

    #[test]
    fn test_next_dbus_backoff_caps_at_30s() {
        assert_eq!(next_dbus_backoff(Duration::from_secs(2)), Duration::from_secs(4));
        assert_eq!(next_dbus_backoff(Duration::from_secs(16)), Duration::from_secs(30));
        assert_eq!(next_dbus_backoff(Duration::from_secs(30)), Duration::from_secs(30));
    }

    #[test]
    fn test_persist_ignored_package_deduplicates() {
        let root = std::env::temp_dir().join(format!("mconnect-notif-cfg-{}", uuid::Uuid::new_v4()));
        let cfg_path = root.join("config.toml");
        Config::default().save_to(&cfg_path).unwrap();

        persist_ignored_package_sync(&cfg_path, "com.example.noisy").unwrap();
        persist_ignored_package_sync(&cfg_path, "com.example.noisy").unwrap();

        let (loaded, _) = Config::load_or_create(Some(&cfg_path)).unwrap();
        let count = loaded
            .notifications
            .ignored_packages
            .iter()
            .filter(|p| p.as_str() == "com.example.noisy")
            .count();
        assert_eq!(count, 1);

        let _ = std::fs::remove_dir_all(&root);
    }
}

use crate::protocol::WireMessage;
use serde_json::json;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use tokio::sync::{broadcast, Mutex};
use tracing::{debug, info, warn};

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
    pub timeout_ms: i32,
    pub event_tx: Option<broadcast::Sender<WireMessage>>,
}

static ROUTER: std::sync::LazyLock<Arc<Mutex<NotificationRouter>>> =
    std::sync::LazyLock::new(|| Arc::new(Mutex::new(NotificationRouter::default())));

/// Initialize notification router with configuration and wire event broadcaster
pub async fn init(
    ignored_packages: &[String],
    timeout_ms: i32,
    event_tx: broadcast::Sender<WireMessage>,
) {
    let mut router = ROUTER.lock().await;
    router.ignored_packages.clear();
    for pkg in ignored_packages {
        router.ignored_packages.insert(pkg.clone());
    }
    // Always exclude own package
    router.ignored_packages.insert("dev.desx".to_string());
    router.timeout_ms = timeout_ms;
    router.event_tx = Some(event_tx);

    info!(
        ignored_count = router.ignored_packages.len(),
        timeout_ms = timeout_ms,
        "Notification router initialized"
    );

    // Spawn background D-Bus listener for user actions (Dismiss on Phone, Mute App)
    tokio::spawn(async move {
        if let Err(e) = run_dbus_signal_listener().await {
            warn!(error = %e, "Notification D-Bus signal listener stopped or unavailable");
        }
    });
}

/// Spawns D-Bus signal monitoring for desktop interactive actions and closes
async fn run_dbus_signal_listener() -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let connection = match zbus::Connection::session().await {
        Ok(c) => c,
        Err(e) => {
            debug!(error = %e, "D-Bus session bus not available for notification signal listener");
            return Ok(());
        }
    };

    let proxy = NotificationsProxy::new(&connection).await?;
    let mut action_stream = proxy.receive_action_invoked().await?;
    let mut close_stream = proxy.receive_notification_closed().await?;

    info!("Listening for desktop notification actions and closures on D-Bus");

    use futures_util::StreamExt;

    loop {
        tokio::select! {
            Some(signal) = action_stream.next() => {
                if let Ok(args) = signal.args() {
                    let id = args.id;
                    let action = args.action_key;
                    debug!(id = id, action = action, "Desktop notification action invoked");

                    let (maybe_target, maybe_tx) = {
                        let router = ROUTER.lock().await;
                        (
                            router.desktop_id_to_key.get(&id).cloned(),
                            router.event_tx.clone(),
                        )
                    };

                    if let (Some((key, pkg)), Some(tx)) = (maybe_target, maybe_tx) {
                        match action {
                            "dismiss" => {
                                info!(key = %key, "User clicked 'Dismiss on Phone'");
                                let msg = WireMessage::event(
                                    "notification_dismiss",
                                    json!({ "key": key }),
                                );
                                let _ = tx.send(msg);
                                let _ = proxy.close_notification(id).await;
                            }
                            "mute" => {
                                info!(pkg = %pkg, "User clicked 'Mute App' on desktop");
                                {
                                    let mut router = ROUTER.lock().await;
                                    router.ignored_packages.insert(pkg.clone());
                                }
                                let msg = WireMessage::event(
                                    "notification_block_package",
                                    json!({ "package_name": pkg }),
                                );
                                let _ = tx.send(msg);
                                let _ = proxy.close_notification(id).await;
                            }
                            _ => {}
                        }
                    }
                }
            }
            Some(signal) = close_stream.next() => {
                if let Ok(args) = signal.args() {
                    let id = args.id;
                    let reason = args.reason;
                    debug!(id = id, reason = reason, "Desktop notification closed");

                    // Reason 2 = closed by the user (dismissed)
                    if reason == 2 {
                        let (maybe_target, maybe_tx) = {
                            let mut router = ROUTER.lock().await;
                            let target = router.desktop_id_to_key.remove(&id);
                            if let Some((ref key, _)) = target {
                                router.key_to_desktop_id.remove(key);
                            }
                            (target, router.event_tx.clone())
                        };

                        if let (Some((key, _)), Some(tx)) = (maybe_target, maybe_tx) {
                            debug!(key = %key, "Notification dismissed by user on desktop");
                            let msg = WireMessage::event(
                                "notification_dismiss",
                                json!({ "key": key }),
                            );
                            let _ = tx.send(msg);
                        }
                    } else {
                        let mut router = ROUTER.lock().await;
                        if let Some((key, _)) = router.desktop_id_to_key.remove(&id) {
                            router.key_to_desktop_id.remove(&key);
                        }
                    }
                }
            }
            else => break,
        }
    }

    Ok(())
}

/// Dispatches an incoming notification posted on Android
pub async fn post_notification(params: &serde_json::Value) -> Result<String, String> {
    let key = params
        .get("key")
        .and_then(|v| v.as_str())
        .ok_or_else(|| "Missing 'key' parameter".to_string())?;

    let package_name = params
        .get("package_name")
        .and_then(|v| v.as_str())
        .unwrap_or("unknown");

    let app_name = params
        .get("app_name")
        .and_then(|v| v.as_str())
        .unwrap_or(package_name);

    let title = params
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or("");

    let body = params
        .get("body")
        .and_then(|v| v.as_str())
        .unwrap_or("");

    let subtext = params
        .get("subtext")
        .and_then(|v| v.as_str());

    let (is_ignored, replaces_id, timeout_ms) = {
        let router = ROUTER.lock().await;
        let is_ignored = router.ignored_packages.contains(package_name) || package_name == "dev.desx";
        let replaces_id = router.key_to_desktop_id.get(key).copied().unwrap_or(0);
        let timeout_ms = router.timeout_ms;
        (is_ignored, replaces_id, timeout_ms)
    };

    if is_ignored {
        debug!(package = %package_name, "Notification ignored by package filter");
        return Ok("ignored".to_string());
    }

    // Connect to session D-Bus
    let connection = zbus::Connection::session()
        .await
        .map_err(|e| format!("D-Bus session bus unavailable: {}", e))?;

    let proxy = NotificationsProxy::new(&connection)
        .await
        .map_err(|e| format!("Notifications proxy unavailable: {}", e))?;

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
        let mut router = ROUTER.lock().await;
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

/// Closes a desktop notification when swiped away or cleared on Android
pub async fn remove_notification(params: &serde_json::Value) -> Result<String, String> {
    let key = params
        .get("key")
        .and_then(|v| v.as_str())
        .ok_or_else(|| "Missing 'key' parameter".to_string())?;

    let maybe_desktop_id = {
        let mut router = ROUTER.lock().await;
        if let Some(id) = router.key_to_desktop_id.remove(key) {
            router.desktop_id_to_key.remove(&id);
            Some(id)
        } else {
            None
        }
    };

    if let Some(desktop_id) = maybe_desktop_id {
        if let Ok(conn) = zbus::Connection::session().await {
            if let Ok(proxy) = NotificationsProxy::new(&conn).await {
                let _ = proxy.close_notification(desktop_id).await;
                info!(key = %key, desktop_id = desktop_id, "Notification closed on desktop");
                return Ok("closed".to_string());
            }
        }
    }

    Ok("not_found".to_string())
}

/// Cleanup tracking maps when a client disconnects
pub async fn reconcile_client_disconnect() {
    let mut router = ROUTER.lock().await;
    router.key_to_desktop_id.clear();
    router.desktop_id_to_key.clear();
    debug!("Cleared notification routing table on client disconnect");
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
        let params = json!({
            "package_name": "com.test",
            "title": "Hello"
        });
        let res = post_notification(&params).await;
        assert!(res.is_err());
        assert_eq!(res.unwrap_err(), "Missing 'key' parameter");
    }

    #[tokio::test]
    async fn test_remove_notification_missing_key() {
        let params = json!({});
        let res = remove_notification(&params).await;
        assert!(res.is_err());
        assert_eq!(res.unwrap_err(), "Missing 'key' parameter");
    }
}

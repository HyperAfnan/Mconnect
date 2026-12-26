use std::collections::HashMap;
use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use tokio::sync::{broadcast, Mutex};
use tracing::warn;
use uuid::Uuid;

use crate::actions::audio_bridge::AudioBridgeService;
use crate::actions::audio_router::AudioRouterService;
use crate::actions::camera::CameraService;
use crate::actions::clipboard::ClipboardService;
use crate::actions::discord::DiscordService;
use crate::actions::notifications::NotificationService;
use crate::actions::obs::ObsService;
use crate::actions::screen_share::ScreenShareService;
use crate::actions::wireless_adb::WirelessAdbService;
use crate::channels::{DaemonChannels, StateWatchers};
use crate::config::Config;
use crate::identity::DeviceIdentity;
use crate::pairing::{PairingSession, TrustedDevices};
use crate::protocol::WireMessage;
use crate::runtime_state::{PendingPairingInfo, RuntimeState};

pub struct PendingPairing {
    pub request_id: String,
    pub device_id: String,
    pub device_name: String,
    pub client_ip: IpAddr,
    pub expires_at: u64,
    pub responder: tokio::sync::oneshot::Sender<bool>,
}

/// Shared daemon state owned explicitly as `Arc<AppState>` and passed into the
/// WebSocket server, control IPC handler, action dispatch, and background workers.
pub struct AppState {
    pub identity: Arc<DeviceIdentity>,
    pub config: Arc<Config>,
    pub config_dir: PathBuf,
    pub runtime: RuntimeState,
    pub channels: DaemonChannels,
    pub audio_router: Arc<AudioRouterService>,
    pub audio_bridge: Arc<AudioBridgeService>,
    pub camera: Arc<CameraService>,
    pub clipboard: Arc<ClipboardService>,
    pub discord: Arc<DiscordService>,
    pub notifications: Arc<NotificationService>,
    pub obs: Arc<ObsService>,
    pub screen_share: Arc<ScreenShareService>,
    pub wireless_adb: Arc<WirelessAdbService>,
    pub trusted: Mutex<TrustedDevices>,
    pub active_pairing: Mutex<Option<PairingSession>>,
    pub last_trusted_mtime: Mutex<Option<SystemTime>>,
    pub auth_failures: Mutex<HashMap<IpAddr, (u32, Option<tokio::time::Instant>)>>,
    pub tls_acceptor: Option<tokio_rustls::TlsAcceptor>,
    pub cert_fingerprint: Option<String>,
    pub pending_pairings: Mutex<HashMap<String, PendingPairing>>,
}

impl AppState {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        identity: Arc<DeviceIdentity>,
        config: Arc<Config>,
        config_dir: PathBuf,
        runtime: RuntimeState,
        channels: DaemonChannels,
        trusted: TrustedDevices,
        last_trusted_mtime: Option<SystemTime>,
        tls_acceptor: Option<tokio_rustls::TlsAcceptor>,
        cert_fingerprint: Option<String>,
    ) -> Self {
        Self {
            identity,
            config,
            config_dir,
            runtime,
            channels,
            audio_router: Arc::new(AudioRouterService::new()),
            audio_bridge: Arc::new(AudioBridgeService::new()),
            camera: Arc::new(CameraService::new()),
            clipboard: Arc::new(ClipboardService::new()),
            discord: Arc::new(DiscordService::new()),
            notifications: Arc::new(NotificationService::new()),
            obs: Arc::new(ObsService::new()),
            screen_share: Arc::new(ScreenShareService::new()),
            wireless_adb: Arc::new(WirelessAdbService::new()),
            trusted: Mutex::new(trusted),
            active_pairing: Mutex::new(None),
            last_trusted_mtime: Mutex::new(last_trusted_mtime),
            auth_failures: Mutex::new(HashMap::new()),
            tls_acceptor,
            cert_fingerprint,
            pending_pairings: Mutex::new(HashMap::new()),
        }
    }

    pub fn event_tx(&self) -> &broadcast::Sender<WireMessage> {
        &self.channels.event_tx
    }

    pub fn state_watch(&self) -> &StateWatchers {
        &self.channels.state_watch
    }

    pub fn disconnect_tx(&self) -> &broadcast::Sender<String> {
        &self.channels.disconnect_tx
    }

    /// Checks if authentication is allowed for this IP. Returns Err if currently locked out.
    pub async fn check_auth_allowed(&self, ip: &IpAddr) -> Result<(), &'static str> {
        let mut failures = self.auth_failures.lock().await;
        if let Some(&(count, Some(lockout_until))) = failures.get(ip) {
            if tokio::time::Instant::now() < lockout_until {
                return Err("TOO_MANY_REQUESTS");
            } else {
                failures.insert(*ip, (count, None));
            }
        }
        Ok(())
    }

    /// Records an authentication failure for this IP.
    /// Imposes backoff delay and temporary lockout if failure count reaches threshold.
    pub async fn record_auth_failure(&self, ip: IpAddr) -> u64 {
        let mut failures = self.auth_failures.lock().await;
        let entry = failures.entry(ip).or_insert((0, None));
        entry.0 += 1;
        let count = entry.0;

        if count >= 10 {
            entry.1 = Some(tokio::time::Instant::now() + std::time::Duration::from_secs(60));
            60_000
        } else if count >= 5 {
            ((count - 4) as u64) * 1000
        } else {
            0
        }
    }

    /// Clears any failure records for this IP on successful authentication.
    pub async fn record_auth_success(&self, ip: &IpAddr) {
        let mut failures = self.auth_failures.lock().await;
        failures.remove(ip);
    }

    /// Reloads `trusted_devices.toml` on demand (e.g., via `devices_reload` control IPC).
    /// Keeps the previous `last_trusted_mtime` on read/parse failure so retries are safe.
    pub async fn reload_trusted_if_modified(&self) -> Vec<String> {
        let trusted_path = self.config_dir.join(TrustedDevices::FILE_NAME);
        let mtime = match std::fs::metadata(&trusted_path).and_then(|m| m.modified()) {
            Ok(t) => t,
            Err(_) => return Vec::new(),
        };

        {
            let last_mtime_lock = self.last_trusted_mtime.lock().await;
            if let Some(last) = *last_mtime_lock {
                if mtime <= last {
                    return Vec::new();
                }
            }
        }

        let content = match std::fs::read_to_string(&trusted_path) {
            Ok(c) => c,
            Err(e) => {
                warn!(error = %e, "Failed to read modified trusted devices; will retry on next reload");
                return Vec::new();
            }
        };

        let (new_trusted, dropped) = match TrustedDevices::parse_toml_dropping_legacy(&content) {
            Ok(res) => res,
            Err(e) => {
                warn!(error = %e, "Failed to parse modified trusted devices; keeping previous trust list");
                return Vec::new();
            }
        };
        if dropped > 0 {
            warn!(dropped, "Dropped legacy token-only entries during trusted_devices reload; mTLS re-pair required");
        }

        let mut trusted_lock = self.trusted.lock().await;
        let old_ids: std::collections::HashSet<String> =
            trusted_lock.devices.iter().map(|d| d.device_id.clone()).collect();
        let new_ids: std::collections::HashSet<String> =
            new_trusted.devices.iter().map(|d| d.device_id.clone()).collect();
        let revoked_ids: Vec<String> = old_ids.difference(&new_ids).cloned().collect();

        *trusted_lock = new_trusted;
        self.runtime.update_paired_count(trusted_lock.devices.len());
        drop(trusted_lock);

        {
            let mut last_mtime_lock = self.last_trusted_mtime.lock().await;
            if last_mtime_lock.is_none_or(|prev| mtime > prev) {
                *last_mtime_lock = Some(mtime);
            }
        }

        for revoked in &revoked_ids {
            warn!(device_id = %revoked, "Device authorization revoked; disconnecting active sessions");
            let _ = self.channels.disconnect_tx.send(revoked.clone());
        }

        revoked_ids
    }

    /// Registers a pending pairing request awaiting desktop approval.
    pub async fn register_pending_pairing(
        &self,
        device_id: String,
        device_name: String,
        client_ip: IpAddr,
        timeout_secs: u64,
    ) -> (String, tokio::sync::oneshot::Receiver<bool>) {
        let request_id = Uuid::new_v4().to_string();
        let (tx, rx) = tokio::sync::oneshot::channel();
        let now_secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();

        let pending = PendingPairing {
            request_id: request_id.clone(),
            device_id: device_id.clone(),
            device_name: device_name.clone(),
            client_ip,
            expires_at: now_secs + timeout_secs,
            responder: tx,
        };

        {
            let mut lock = self.pending_pairings.lock().await;
            lock.insert(request_id.clone(), pending);
        }

        self.runtime.set_pending_pairing(Some(PendingPairingInfo {
            request_id: request_id.clone(),
            device_id,
            device_name,
            ip: client_ip.to_string(),
            expires_at: now_secs + timeout_secs,
        }));

        (request_id, rx)
    }

    /// Resolves a pending pairing request by request ID.
    pub async fn resolve_pending_pairing(&self, request_id: &str, approved: bool) -> bool {
        let mut lock = self.pending_pairings.lock().await;
        if let Some(pending) = lock.remove(request_id) {
            let next_pending = lock.values().next().map(|p| PendingPairingInfo {
                request_id: p.request_id.clone(),
                device_id: p.device_id.clone(),
                device_name: p.device_name.clone(),
                ip: p.client_ip.to_string(),
                expires_at: p.expires_at,
            });
            self.runtime.set_pending_pairing(next_pending);
            let _ = pending.responder.send(approved);
            true
        } else {
            false
        }
    }

    /// Resolves the first pending pairing request if available.
    pub async fn resolve_first_pending_pairing(&self, approved: bool) -> Option<String> {
        let mut lock = self.pending_pairings.lock().await;
        let first_id = lock.keys().next().cloned();
        if let Some(id) = first_id {
            if let Some(pending) = lock.remove(&id) {
                let next_pending = lock.values().next().map(|p| PendingPairingInfo {
                    request_id: p.request_id.clone(),
                    device_id: p.device_id.clone(),
                    device_name: p.device_name.clone(),
                    ip: p.client_ip.to_string(),
                    expires_at: p.expires_at,
                });
                self.runtime.set_pending_pairing(next_pending);
                let _ = pending.responder.send(approved);
                return Some(id);
            }
        }
        None
    }

    /// Returns a list of current pending pairing requests.
    pub async fn list_pending_pairings(&self) -> Vec<serde_json::Value> {
        let lock = self.pending_pairings.lock().await;
        lock.values()
            .map(|p| {
                serde_json::json!({
                    "request_id": p.request_id,
                    "device_name": p.device_name,
                    "device_id": p.device_id,
                    "client_ip": p.client_ip.to_string(),
                    "expires_at": p.expires_at,
                })
            })
            .collect()
    }
}

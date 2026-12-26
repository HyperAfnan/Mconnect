use crate::config::Config;
use crate::identity::DeviceIdentity;
use crate::pairing::{PairedDevice, PairingSession, TrustedDevices};
use crate::protocol::{HelloPayload, PairRequestPayload, WireMessage, CURRENT_PROTOCOL_VERSION};
use futures_util::{SinkExt, StreamExt};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, SocketAddr};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};
use thiserror::Error;
use tokio::net::TcpListener;
use tokio::sync::{broadcast, Mutex};
use tokio_tungstenite::tungstenite::Message;
use tracing::{error, info, warn};
use uuid::Uuid;

#[derive(Debug, Error)]
pub enum ServerError {
    #[error("I/O error binding TCP server: {0}")]
    Io(#[from] std::io::Error),
    #[error("TLS initialization failed: {0}")]
    Tls(String),
}

/// Validates whether a peer IP belongs to a private LAN, link-local, or loopback network.
pub fn is_trusted_peer_ip(ip: &IpAddr) -> bool {
    match ip {
        IpAddr::V4(ipv4) => {
            ipv4.is_loopback() || ipv4.is_private() || ipv4.is_link_local()
        }
        IpAddr::V6(ipv6) => {
            if let Some(v4) = ipv6.to_ipv4_mapped() {
                v4.is_loopback() || v4.is_private() || v4.is_link_local()
            } else {
                ipv6.is_loopback() || ipv6.is_unicast_link_local() || ipv6.is_unique_local()
            }
        }
    }
}

pub enum MaybeTlsStream {
    Plain(tokio::net::TcpStream),
    Tls(tokio_rustls::server::TlsStream<tokio::net::TcpStream>),
}

impl tokio::io::AsyncRead for MaybeTlsStream {
    fn poll_read(
        self: std::pin::Pin<&mut Self>,
        cx: &mut std::task::Context<'_>,
        buf: &mut tokio::io::ReadBuf<'_>,
    ) -> std::task::Poll<std::io::Result<()>> {
        match self.get_mut() {
            MaybeTlsStream::Plain(s) => std::pin::Pin::new(s).poll_read(cx, buf),
            MaybeTlsStream::Tls(s) => std::pin::Pin::new(s).poll_read(cx, buf),
        }
    }
}

impl tokio::io::AsyncWrite for MaybeTlsStream {
    fn poll_write(
        self: std::pin::Pin<&mut Self>,
        cx: &mut std::task::Context<'_>,
        buf: &[u8],
    ) -> std::task::Poll<std::io::Result<usize>> {
        match self.get_mut() {
            MaybeTlsStream::Plain(s) => std::pin::Pin::new(s).poll_write(cx, buf),
            MaybeTlsStream::Tls(s) => std::pin::Pin::new(s).poll_write(cx, buf),
        }
    }
    fn poll_flush(
        self: std::pin::Pin<&mut Self>,
        cx: &mut std::task::Context<'_>,
    ) -> std::task::Poll<std::io::Result<()>> {
        match self.get_mut() {
            MaybeTlsStream::Plain(s) => std::pin::Pin::new(s).poll_flush(cx),
            MaybeTlsStream::Tls(s) => std::pin::Pin::new(s).poll_flush(cx),
        }
    }
    fn poll_shutdown(
        self: std::pin::Pin<&mut Self>,
        cx: &mut std::task::Context<'_>,
    ) -> std::task::Poll<std::io::Result<()>> {
        match self.get_mut() {
            MaybeTlsStream::Plain(s) => std::pin::Pin::new(s).poll_shutdown(cx),
            MaybeTlsStream::Tls(s) => std::pin::Pin::new(s).poll_shutdown(cx),
        }
    }
}

pub struct PendingPairing {
    pub request_id: String,
    pub device_id: String,
    pub device_name: String,
    pub client_ip: IpAddr,
    pub expires_at: u64,
    pub responder: tokio::sync::oneshot::Sender<bool>,
}

pub struct ServerState {
    pub identity: Arc<DeviceIdentity>,
    pub config: Arc<Config>,
    pub config_dir: PathBuf,
    pub trusted: Mutex<TrustedDevices>,
    pub active_pairing: Mutex<Option<PairingSession>>,
    pub event_tx: broadcast::Sender<WireMessage>,
    pub disconnect_tx: broadcast::Sender<String>,
    pub last_trusted_mtime: Mutex<Option<SystemTime>>,
    pub auth_failures: Mutex<HashMap<IpAddr, (u32, Option<tokio::time::Instant>)>>,
    pub tls_acceptor: Option<tokio_rustls::TlsAcceptor>,
    pub cert_fingerprint: Option<String>,
    pub pending_pairings: Mutex<HashMap<String, PendingPairing>>,
}

impl ServerState {
    /// Checks if authentication is allowed for this IP. Returns Err if currently locked out.
    pub async fn check_auth_allowed(&self, ip: &IpAddr) -> Result<(), &'static str> {
        let mut failures = self.auth_failures.lock().await;
        if let Some(&(count, Some(lockout_until))) = failures.get(ip) {
            if tokio::time::Instant::now() < lockout_until {
                return Err("TOO_MANY_REQUESTS");
            } else {
                // Lockout period expired; reset lockout timestamp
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
            // 60-second lockout
            entry.1 = Some(tokio::time::Instant::now() + std::time::Duration::from_secs(60));
            60_000
        } else if count >= 5 {
            // Progressive backoff: (count - 4) * 1000ms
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

    /// Checks trusted_devices.toml on disk. If modified since last check,
    /// reloads the devices list, detects removed (revoked) device IDs,
    /// updates in-memory state and runtime state, and broadcasts revoked IDs on disconnect_tx.
    /// Returns the list of revoked device IDs detected in this reload.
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
                warn!(error = %e, "Failed to read modified trusted devices; will retry on next tick");
                return Vec::new();
            }
        };

        let new_trusted: TrustedDevices = match toml::from_str(&content) {
            Ok(t) => t,
            Err(e) => {
                warn!(error = %e, "Failed to parse modified trusted devices; keeping previous trust list and retrying");
                return Vec::new();
            }
        };

        let mut trusted_lock = self.trusted.lock().await;
        let old_ids: HashSet<String> = trusted_lock.devices.iter().map(|d| d.device_id.clone()).collect();
        let new_ids: HashSet<String> = new_trusted.devices.iter().map(|d| d.device_id.clone()).collect();

        // Any ID that was in old_ids but not in new_ids has been revoked
        let revoked_ids: Vec<String> = old_ids.difference(&new_ids).cloned().collect();

        *trusted_lock = new_trusted;
        crate::runtime_state::update_paired_count(trusted_lock.devices.len());
        drop(trusted_lock);

        {
            let mut last_mtime_lock = self.last_trusted_mtime.lock().await;
            if last_mtime_lock.is_none_or(|prev| mtime > prev) {
                *last_mtime_lock = Some(mtime);
            }
        }

        for revoked in &revoked_ids {
            warn!(device_id = %revoked, "Device authorization revoked; disconnecting active sessions");
            let _ = self.disconnect_tx.send(revoked.clone());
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

        crate::runtime_state::set_pending_pairing(Some(crate::runtime_state::PendingPairingInfo {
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
            let next_pending = lock.values().next().map(|p| crate::runtime_state::PendingPairingInfo {
                request_id: p.request_id.clone(),
                device_id: p.device_id.clone(),
                device_name: p.device_name.clone(),
                ip: p.client_ip.to_string(),
                expires_at: p.expires_at,
            });
            crate::runtime_state::set_pending_pairing(next_pending);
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
                let next_pending = lock.values().next().map(|p| crate::runtime_state::PendingPairingInfo {
                    request_id: p.request_id.clone(),
                    device_id: p.device_id.clone(),
                    device_name: p.device_name.clone(),
                    ip: p.client_ip.to_string(),
                    expires_at: p.expires_at,
                });
                crate::runtime_state::set_pending_pairing(next_pending);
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

pub struct DeckServer {
    state: Arc<ServerState>,
    listener: TcpListener,
}

impl DeckServer {
    pub async fn bind(
        config: Arc<Config>,
        identity: Arc<DeviceIdentity>,
        config_dir: PathBuf,
    ) -> Result<Self, ServerError> {
        let (tls_acceptor, cert_fingerprint) = if config.server.tls_enabled {
            let ident = crate::tls::load_or_generate_tls_identity(
                &config_dir,
                &config.device.resolved_name(),
            )
            .map_err(|e| ServerError::Tls(e.to_string()))?;
            info!(
                fingerprint = %ident.cert_fingerprint_sha256,
                "TLS encryption active; certificate fingerprint loaded"
            );
            let acceptor = tokio_rustls::TlsAcceptor::from(ident.server_config);
            crate::actions::camera::set_camera_tls_acceptor(Some(acceptor.clone()));
            (Some(acceptor), Some(ident.cert_fingerprint_sha256))
        } else {
            crate::actions::camera::set_camera_tls_acceptor(None);
            (None, None)
        };
        crate::actions::camera::set_camera_server_config(
            config.server.bind_address.clone(),
            config.server.port,
            config.server.tls_enabled,
        );

        let bind_addr = format!("{}:{}", config.server.bind_address, config.server.port);
        let listener = TcpListener::bind(&bind_addr).await?;

        let (trusted, trusted_path) = TrustedDevices::load_or_create(&config_dir).unwrap_or_default();
        let mtime = std::fs::metadata(&trusted_path).ok().and_then(|m| m.modified().ok());
        let (event_tx, _) = broadcast::channel(64);
        let (disconnect_tx, _) = broadcast::channel(16);

        let state = Arc::new(ServerState {
            identity,
            config,
            config_dir,
            trusted: Mutex::new(trusted),
            active_pairing: Mutex::new(None),
            event_tx,
            disconnect_tx,
            last_trusted_mtime: Mutex::new(mtime),
            auth_failures: Mutex::new(HashMap::new()),
            tls_acceptor,
            cert_fingerprint,
            pending_pairings: Mutex::new(HashMap::new()),
        });

        info!(address = %bind_addr, "WebSocket server listening");

        Ok(Self { state, listener })
    }

    pub fn event_sender(&self) -> broadcast::Sender<WireMessage> {
        self.state.event_tx.clone()
    }

    #[allow(dead_code)]
    pub fn state(&self) -> Arc<ServerState> {
        Arc::clone(&self.state)
    }

    pub async fn run(self) {
        // Spawn background task to watch trusted_devices.toml for external revocations
        let watcher_state = Arc::clone(&self.state);
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(std::time::Duration::from_millis(500));
            loop {
                interval.tick().await;
                watcher_state.reload_trusted_if_modified().await;
            }
        });

        // Spawn background control socket for CLI / IPC pairing approval
        let control_state = Arc::clone(&self.state);
        tokio::spawn(async move {
            let runtime_dir = crate::runtime_state::resolve_secure_runtime_dir();
            let sock_path = runtime_dir.join("mconnect-control.sock");
            let _ = std::fs::remove_file(&sock_path);
            match tokio::net::UnixListener::bind(&sock_path) {
                    Ok(listener) => {
                        #[cfg(unix)]
                        {
                            use std::os::unix::fs::PermissionsExt;
                            let _ = std::fs::set_permissions(&sock_path, std::fs::Permissions::from_mode(0o600));
                        }
                        info!(path = %sock_path.display(), "Control socket listening");
                        loop {
                            if let Ok((stream, _)) = listener.accept().await {
                                let state_ref = Arc::clone(&control_state);
                                tokio::spawn(handle_control_client(
                                    stream,
                                    state_ref,
                                    CONTROL_SOCKET_READ_TIMEOUT,
                                ));
                            }
                        }
                    }
                    Err(e) => {
                        warn!(error = %e, "Failed to bind mconnect-control.sock; CLI IPC disabled");
                    }
                }
        });

        loop {
            match self.listener.accept().await {
                Ok((stream, peer_addr)) => {
                    if self.state.config.server.allow_only_private_network && !is_trusted_peer_ip(&peer_addr.ip()) {
                        warn!(peer = %peer_addr, "Dropping connection from non-private/non-loopback network interface");
                        continue;
                    }

                    let state = Arc::clone(&self.state);
                    tokio::spawn(async move {
                        let maybe_stream = if let Some(ref acceptor) = state.tls_acceptor {
                            match acceptor.accept(stream).await {
                                Ok(tls_stream) => MaybeTlsStream::Tls(tls_stream),
                                Err(e) => {
                                    warn!(peer = %peer_addr, error = %e, "TLS handshake failed on WebSocket connection");
                                    return;
                                }
                            }
                        } else {
                            MaybeTlsStream::Plain(stream)
                        };

                        if let Err(e) = handle_connection(maybe_stream, peer_addr, state).await {
                            warn!(peer = %peer_addr, error = %e, "Connection closed with error");
                        }
                    });
                }
                Err(e) => {
                    error!(error = %e, "TCP accept error");
                    break;
                }
            }
        }
    }
}

const CONTROL_SOCKET_READ_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(5);

async fn handle_control_client(
    stream: tokio::net::UnixStream,
    state_ref: Arc<ServerState>,
    read_timeout: std::time::Duration,
) {
    use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
    let (reader, mut writer) = stream.into_split();
    let mut lines = BufReader::new(reader).lines();

    loop {
        let line = match tokio::time::timeout(read_timeout, lines.next_line()).await {
            Ok(Ok(Some(l))) => l,
            Ok(Ok(None)) => break,
            Ok(Err(e)) => {
                warn!(error = %e, "Control socket read error");
                break;
            }
            Err(_) => {
                warn!("Control socket client timed out waiting for request");
                let err = serde_json::json!({ "status": "error", "message": "Read timeout" });
                let mut resp_str = serde_json::to_string(&err).unwrap_or_default();
                resp_str.push('\n');
                let _ = writer.write_all(resp_str.as_bytes()).await;
                break;
            }
        };

        let parsed: serde_json::Value = match serde_json::from_str(&line) {
            Ok(v) => v,
            Err(e) => {
                warn!(error = %e, "Invalid JSON received on control socket");
                let err = serde_json::json!({ "status": "error", "message": "Invalid JSON request" });
                let mut resp_str = serde_json::to_string(&err).unwrap_or_default();
                resp_str.push('\n');
                if writer.write_all(resp_str.as_bytes()).await.is_err() {
                    break;
                }
                continue;
            }
        };

        let action = parsed.get("action").and_then(|a| a.as_str()).unwrap_or("");
        let resp = match action {
            "approve" => {
                let req_id = parsed.get("request_id").and_then(|r| r.as_str());
                let ok = match req_id {
                    Some(id) => state_ref.resolve_pending_pairing(id, true).await,
                    None => state_ref.resolve_first_pending_pairing(true).await.is_some(),
                };
                serde_json::json!({ "status": if ok { "ok" } else { "not_found" } })
            }
            "deny" => {
                let req_id = parsed.get("request_id").and_then(|r| r.as_str());
                let ok = match req_id {
                    Some(id) => state_ref.resolve_pending_pairing(id, false).await,
                    None => state_ref.resolve_first_pending_pairing(false).await.is_some(),
                };
                serde_json::json!({ "status": if ok { "ok" } else { "not_found" } })
            }
            "list_pending" => {
                let pending = state_ref.list_pending_pairings().await;
                serde_json::json!({ "status": "ok", "pending": pending })
            }
            "get_fingerprint" => {
                serde_json::json!({ "status": "ok", "fingerprint": state_ref.cert_fingerprint })
            }
            "adb_connect" => {
                match crate::runtime_state::get_connected_client_ip() {
                    Some(ip) => match crate::actions::wireless_adb::request_remote_enable(ip).await {
                        Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                        Err(err) => serde_json::json!({ "status": "error", "message": err }),
                    },
                    None => serde_json::json!({ "status": "error", "message": "No Android device is currently connected to MConnect" }),
                }
            }
            "adb_disconnect" => {
                match crate::runtime_state::get_connected_client_ip() {
                    Some(ip) => match crate::actions::wireless_adb::request_remote_disable(ip).await {
                        Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                        Err(err) => serde_json::json!({ "status": "error", "message": err }),
                    },
                    None => {
                        let st = crate::actions::wireless_adb::get_state(None).await;
                        if let Some(ep) = st.endpoint.as_deref() {
                            if let Ok(addr) = ep.parse::<SocketAddr>() {
                                let _ = crate::actions::wireless_adb::disconnect_for_peer(addr.ip()).await;
                            }
                        }
                        serde_json::json!({ "status": "ok", "message": "Wireless ADB disconnected" })
                    }
                }
            }
            "adb_status" => {
                let peer_ip = crate::runtime_state::get_connected_client_ip();
                let st = crate::actions::wireless_adb::get_state(peer_ip).await;
                serde_json::json!({ "status": "ok", "wireless_adb": st })
            }
            "adb_pair" => {
                let code = parsed.get("pairing_code").and_then(|c| c.as_str()).unwrap_or("");
                match crate::runtime_state::get_connected_client_ip() {
                    Some(ip) => match crate::actions::wireless_adb::pair_for_peer(ip, code).await {
                        Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                        Err(err) => serde_json::json!({ "status": "error", "message": err }),
                    },
                    None => serde_json::json!({ "status": "error", "message": "No Android device is currently connected to MConnect" }),
                }
            }
            "screen_start" => {
                let params = parsed.get("params").unwrap_or(&serde_json::Value::Null);
                match crate::runtime_state::get_connected_client_ip() {
                    Some(ip) => match crate::actions::screen_share::start_for_peer(ip, params, true).await {
                        Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                        Err(err) => serde_json::json!({ "status": "error", "message": err }),
                    },
                    None => serde_json::json!({ "status": "error", "message": "No Android device is currently connected to MConnect" }),
                }
            }
            "screen_stop" => {
                let peer_ip = crate::runtime_state::get_connected_client_ip();
                match crate::actions::screen_share::stop_and_disable_adb(peer_ip).await {
                    Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                    Err(err) => serde_json::json!({ "status": "error", "message": err }),
                }
            }
            "screen_off" => {
                let peer_ip = crate::runtime_state::get_connected_client_ip();
                match crate::actions::screen_share::stop_and_power_off(peer_ip).await {
                    Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                    Err(err) => serde_json::json!({ "status": "error", "message": err }),
                }
            }
            "screen_status" => {
                let st = crate::actions::screen_share::get_state().await;
                serde_json::json!({ "status": "ok", "screen_share": st })
            }
            "mic_toggle" => {
                if crate::runtime_state::get_connected_client_ip().is_none() {
                    serde_json::json!({ "status": "error", "message": "No Android device is currently connected" })
                } else {
                    let enable = !crate::runtime_state::is_mic_active();
                    let msg = WireMessage {
                        msg_type: "event".to_string(),
                        id: None,
                        payload: Some(serde_json::json!({
                            "event_type": "mic_set_enabled",
                            "data": { "enabled": enable },
                        })),
                    };
                    match state_ref.event_tx.send(msg) {
                        Ok(_) => serde_json::json!({ "status": "ok", "enabled": enable, "message": if enable { "Requested phone mic ON" } else { "Requested phone mic OFF" } }),
                        Err(_) => serde_json::json!({ "status": "error", "message": "No connected Android client" }),
                    }
                }
            }
            "camera_toggle" => {
                if crate::runtime_state::get_connected_client_ip().is_none() {
                    serde_json::json!({ "status": "error", "message": "No Android device is currently connected" })
                } else {
                    let enable = !crate::runtime_state::is_camera_active();
                    let msg = WireMessage {
                        msg_type: "event".to_string(),
                        id: None,
                        payload: Some(serde_json::json!({
                            "event_type": "camera_set_enabled",
                            "data": { "enabled": enable },
                        })),
                    };
                    match state_ref.event_tx.send(msg) {
                        Ok(_) => serde_json::json!({ "status": "ok", "enabled": enable, "message": if enable { "Requested virtual camera ON" } else { "Requested virtual camera OFF" } }),
                        Err(_) => serde_json::json!({ "status": "error", "message": "No connected Android client" }),
                    }
                }
            }
            "record_toggle" => {
                match crate::actions::discord::toggle_vc_record().await {
                    Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                    Err(err) => serde_json::json!({ "status": "error", "message": err }),
                }
            }
            _ => serde_json::json!({ "status": "unknown_action" }),
        };
        let mut resp_str = serde_json::to_string(&resp).unwrap_or_default();
        resp_str.push('\n');
        if writer.write_all(resp_str.as_bytes()).await.is_err() {
            break;
        }
    }
}

const WS_AUTH_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(10);
const WS_IDLE_TIMEOUT: std::time::Duration = std::time::Duration::from_secs(50);
const MIN_CONTROL_FRAME_BYTES: usize = 64 * 1024;
const PRE_AUTH_MAX_TEXT_BYTES: usize = 64 * 1024;
const WS_CLIPBOARD_HEADROOM_BYTES: usize = 256 * 1024;
const HARD_MAX_WS_BYTES: usize = 4 * 1024 * 1024;

/// Computes `(max_frame_size, max_message_size)` for incoming WebSocket frames.
/// Uses the same value for both because OkHttp sends unfragmented single frames.
/// Default 1 MiB clipboard cap maps to exactly 1.25 MiB (`1_310_720` bytes).
pub(crate) fn ws_limits_for_clipboard(clipboard_enabled: bool, max_clipboard_bytes: usize) -> (usize, usize) {
    if !clipboard_enabled || max_clipboard_bytes == 0 {
        return (MIN_CONTROL_FRAME_BYTES, MIN_CONTROL_FRAME_BYTES);
    }
    let limit = max_clipboard_bytes
        .saturating_add(WS_CLIPBOARD_HEADROOM_BYTES)
        .clamp(MIN_CONTROL_FRAME_BYTES, HARD_MAX_WS_BYTES);
    (limit, limit)
}

async fn handle_connection(
    stream: MaybeTlsStream,
    peer_addr: SocketAddr,
    state: Arc<ServerState>,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let session_id = Uuid::new_v4().to_string();
    let mut authenticated_device_id: Option<String> = None;
    let res = run_ws_session(stream, peer_addr, state, &session_id, &mut authenticated_device_id).await;

    // Only tear down shared subsystems when the last active authenticated session disconnects
    if authenticated_device_id.is_some() {
        let was_last_client = crate::runtime_state::set_client_disconnected(&session_id);
        if was_last_client {
            crate::actions::discord::reconcile_client_disconnect().await;
            crate::actions::camera::reconcile_client_disconnect().await;
            crate::actions::notifications::reconcile_client_disconnect().await;
            crate::actions::wireless_adb::reconcile_client_disconnect().await;
        }
    }

    info!(peer = %peer_addr, session_id = %session_id, device_id = ?authenticated_device_id, "Client disconnected");
    res
}

async fn reject_auth_and_close(
    ws: &mut tokio_tungstenite::WebSocketStream<MaybeTlsStream>,
    state: &ServerState,
    peer_ip: IpAddr,
    code: &str,
    message: &str,
    record_failure: bool,
) {
    if record_failure {
        let delay_ms = state.record_auth_failure(peer_ip).await;
        if delay_ms > 0 {
            tokio::time::sleep(std::time::Duration::from_millis(delay_ms.min(5000))).await;
        }
    }
    let err = WireMessage::auth_error(code, message);
    if let Ok(json) = serde_json::to_string(&err) {
        let _ = ws.send(Message::Text(json.into())).await;
    }
    let _ = ws.close(None).await;
}

async fn run_ws_session(
    stream: MaybeTlsStream,
    peer_addr: SocketAddr,
    state: Arc<ServerState>,
    session_id: &str,
    authenticated_device_id: &mut Option<String>,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let (max_frame_size, max_message_size) = ws_limits_for_clipboard(
        state.config.clipboard.enabled,
        state.config.clipboard.max_size_bytes,
    );
    let mut ws_config = tokio_tungstenite::tungstenite::protocol::WebSocketConfig::default();
    ws_config.max_message_size = Some(max_message_size);
    ws_config.max_frame_size = Some(max_frame_size);
    let mut ws = tokio_tungstenite::accept_async_with_config(stream, Some(ws_config)).await?;
    info!(
        peer = %peer_addr,
        max_frame_size,
        max_message_size,
        "WebSocket handshake completed"
    );

    // Subscribe to event_tx only after authentication so idle unauthenticated sockets
    // never trigger host polling in metrics.rs or audio_router.rs.
    let mut event_rx: Option<broadcast::Receiver<WireMessage>> =
        authenticated_device_id.as_ref().map(|_| state.event_tx.subscribe());
    let mut disconnect_rx = state.disconnect_tx.subscribe();
    let initial_timeout = if authenticated_device_id.is_some() { WS_IDLE_TIMEOUT } else { WS_AUTH_TIMEOUT };
    let idle_sleep = tokio::time::sleep(initial_timeout);
    tokio::pin!(idle_sleep);

    loop {
        tokio::select! {
            // Reclaim silently dead / half-open sockets (Android pings every 10s)
            _ = &mut idle_sleep => {
                warn!(peer = %peer_addr, device_id = ?authenticated_device_id, "WebSocket idle timeout exceeded; closing stale connection");
                let _ = ws.close(None).await;
                break;
            }
            // Disconnection signal for revoked devices
            Ok(revoked_id) = disconnect_rx.recv() => {
                if authenticated_device_id.as_deref() == Some(&revoked_id) {
                    warn!(peer = %peer_addr, device_id = %revoked_id, "Device authorization revoked; terminating connection immediately");
                    let err = WireMessage::auth_error("REVOKED", "Device authorization has been revoked");
                    let _ = ws.send(Message::Text(serde_json::to_string(&err)?.into())).await;
                    let _ = ws.close(None).await;
                    break;
                }
            }
            // Outgoing broadcast events (subscribed only after authentication)
            event_res = async {
                match event_rx.as_mut() {
                    Some(rx) => rx.recv().await,
                    None => std::future::pending().await,
                }
            } => {
                match event_res {
                    Ok(event_msg) => {
                        let json = serde_json::to_string(&event_msg)?;
                        ws.send(Message::Text(json.into())).await?;
                    }
                    Err(broadcast::error::RecvError::Lagged(skipped)) => {
                        warn!(peer = %peer_addr, skipped, "Event receiver lagged; continuing session");
                    }
                    Err(broadcast::error::RecvError::Closed) => {
                        event_rx = None;
                    }
                }
            }
            // Incoming client messages
            msg_opt = ws.next() => {
                if authenticated_device_id.is_some() {
                    idle_sleep.as_mut().reset(tokio::time::Instant::now() + WS_IDLE_TIMEOUT);
                }
                let msg = match msg_opt {
                    Some(Ok(m)) => m,
                    Some(Err(e)) => return Err(Box::new(e)),
                    None => break, // Connection closed
                };

                match msg {
                    Message::Text(text) => {
                        if authenticated_device_id.is_none() && text.len() > PRE_AUTH_MAX_TEXT_BYTES {
                            warn!(
                                peer = %peer_addr,
                                bytes = text.len(),
                                limit = PRE_AUTH_MAX_TEXT_BYTES,
                                "Rejected oversized pre-authentication text message"
                            );
                            let err = WireMessage::auth_error(
                                "PAYLOAD_TOO_LARGE",
                                "Message exceeds pre-authentication size limit",
                            );
                            let _ = ws.send(Message::Text(serde_json::to_string(&err)?.into())).await;
                            break;
                        }

                        let wire: WireMessage = match serde_json::from_str(&text) {
                            Ok(w) => w,
                            Err(e) => {
                                warn!(peer = %peer_addr, error = %e, "Invalid JSON message received");
                                if authenticated_device_id.is_none() {
                                    reject_auth_and_close(
                                        &mut ws,
                                        &state,
                                        peer_addr.ip(),
                                        "INVALID_PAYLOAD",
                                        "Malformed JSON message",
                                        true,
                                    )
                                    .await;
                                    break;
                                }
                                continue;
                            }
                        };

                        match wire.msg_type.as_str() {
                            "ping" => {
                                if authenticated_device_id.is_none() {
                                    warn!(peer = %peer_addr, "Rejected unauthenticated JSON ping");
                                    reject_auth_and_close(
                                        &mut ws,
                                        &state,
                                        peer_addr.ip(),
                                        "UNAUTHORIZED",
                                        "Must authenticate with hello first",
                                        false,
                                    )
                                    .await;
                                    break;
                                }
                                let pong = WireMessage::pong(wire.id);
                                let json = serde_json::to_string(&pong)?;
                                ws.send(Message::Text(json.into())).await?;
                            }
                            "pair_request" => {
                                if let Err(_) = state.check_auth_allowed(&peer_addr.ip()).await {
                                    warn!(peer = %peer_addr, "Pair request rejected: IP locked out due to repeated failures");
                                    let err = WireMessage::auth_error("TOO_MANY_REQUESTS", "Too many failed attempts. Temporary lockout in effect.");
                                    ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                    let _ = ws.close(None).await;
                                    break;
                                }

                                let payload: PairRequestPayload = match wire.payload {
                                    Some(p) => match serde_json::from_value(p) {
                                        Ok(parsed) => parsed,
                                        Err(e) => {
                                            warn!(peer = %peer_addr, error = %e, "Malformed pair_request payload");
                                            reject_auth_and_close(
                                                &mut ws,
                                                &state,
                                                peer_addr.ip(),
                                                "INVALID_PAYLOAD",
                                                "Invalid pair request payload",
                                                true,
                                            )
                                            .await;
                                            break;
                                        }
                                    },
                                    None => {
                                        warn!(peer = %peer_addr, "Missing pair_request payload");
                                        reject_auth_and_close(
                                            &mut ws,
                                            &state,
                                            peer_addr.ip(),
                                            "INVALID_PAYLOAD",
                                            "Missing pair payload",
                                            true,
                                        )
                                        .await;
                                        break;
                                    }
                                };

                                let is_token_valid = {
                                    let mut pairing_lock = state.active_pairing.lock().await;
                                    let mut valid = false;
                                    if let Some(session) = &*pairing_lock {
                                        valid = !session.is_expired() && crate::pairing::constant_time_eq(&session.payload.pairing_token, &payload.pairing_token);
                                        if valid {
                                            *pairing_lock = None;
                                        }
                                    }
                                    if !valid {
                                        let pairing_file = state.config_dir.join(PairingSession::FILE_NAME);
                                        let parsed = std::fs::read_to_string(&pairing_file)
                                            .ok()
                                            .and_then(|c| serde_json::from_str::<PairingSession>(&c).ok());
                                        if let Some(file_session) = parsed {
                                            valid = !file_session.is_expired() && crate::pairing::constant_time_eq(&file_session.payload.pairing_token, &payload.pairing_token);
                                            if valid {
                                                let _ = std::fs::remove_file(&pairing_file);
                                            }
                                        }
                                    }
                                    valid
                                };

                                if is_token_valid {
                                    state.record_auth_success(&peer_addr.ip()).await;

                                    let is_approved = if state.config.security.require_approval {
                                        info!(
                                            device = %payload.device_name,
                                            device_id = %payload.device_id,
                                            peer = %peer_addr,
                                            "Pair request requires interactive desktop approval; awaiting confirmation"
                                        );
                                        let timeout_secs = state.config.security.pairing_timeout_secs;
                                        let (req_id, rx) = state.register_pending_pairing(
                                            payload.device_id.clone(),
                                            payload.device_name.clone(),
                                            peer_addr.ip(),
                                            timeout_secs,
                                        ).await;

                                        let (notif_decision_tx, notif_decision_rx) = tokio::sync::oneshot::channel::<bool>();
                                        let notif_close_tx = crate::actions::notifications::spawn_pairing_notification(
                                            req_id.clone(),
                                            payload.device_name.clone(),
                                            peer_addr.ip().to_string(),
                                            timeout_secs,
                                            notif_decision_tx,
                                        );

                                        let wait_notif = async {
                                            match notif_decision_rx.await {
                                                Ok(decision) => decision,
                                                // If D-Bus is unavailable or the popup is dismissed
                                                // without clicking Accept/Reject, stay pending so the
                                                // operator can respond in Control Center or CLI.
                                                Err(_) => std::future::pending().await,
                                            }
                                        };

                                        let approved = match tokio::time::timeout(
                                            std::time::Duration::from_secs(timeout_secs),
                                            async {
                                                tokio::select! {
                                                    res = rx => res.unwrap_or(false),
                                                    decision = wait_notif => {
                                                        state.resolve_pending_pairing(&req_id, decision).await;
                                                        decision
                                                    }
                                                }
                                            },
                                        ).await {
                                            Ok(approved) => approved,
                                            Err(_) => {
                                                warn!(request_id = %req_id, "Pair request timed out awaiting desktop approval");
                                                state.resolve_pending_pairing(&req_id, false).await;
                                                false
                                            }
                                        };

                                        let _ = notif_close_tx.send(());
                                        approved
                                    } else {
                                        true
                                    };

                                    if !is_approved {
                                        warn!(device = %payload.device_name, "Pairing was rejected or timed out by desktop operator");
                                        reject_auth_and_close(
                                            &mut ws,
                                            &state,
                                            peer_addr.ip(),
                                            "PAIRING_DENIED",
                                            "Pairing request was not approved by the desktop operator",
                                            false,
                                        )
                                        .await;
                                        break;
                                    }

                                    let permanent_token = format!("{}-{}", Uuid::new_v4().simple(), Uuid::new_v4().simple());
                                    let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_secs();

                                    let device = PairedDevice {
                                        device_id: payload.device_id.clone(),
                                        device_name: payload.device_name.clone(),
                                        auth_token: permanent_token.clone(),
                                        paired_at_unix_secs: now,
                                    };

                                    let mut trusted_lock = state.trusted.lock().await;
                                    trusted_lock.add_or_update(device);
                                    let trusted_path = state.config_dir.join(TrustedDevices::FILE_NAME);
                                    let _ = trusted_lock.save(&trusted_path);
                                    let paired_count = trusted_lock.devices.len();
                                    if let Ok(meta) = std::fs::metadata(&trusted_path) {
                                        if let Ok(mtime) = meta.modified() {
                                            let mut last_mtime_lock = state.last_trusted_mtime.lock().await;
                                            *last_mtime_lock = Some(mtime);
                                        }
                                    }
                                    drop(trusted_lock);
                                    crate::runtime_state::update_paired_count(paired_count);

                                    info!(
                                        device = %payload.device_name,
                                        device_id = %payload.device_id,
                                        "Pairing successful and approved"
                                    );

                                    let reply = WireMessage::pair_response(wire.id, "approved", &permanent_token);
                                    ws.send(Message::Text(serde_json::to_string(&reply)?.into())).await?;
                                    *authenticated_device_id = Some(payload.device_id.clone());
                                    event_rx = Some(state.event_tx.subscribe());
                                    idle_sleep.as_mut().reset(tokio::time::Instant::now() + WS_IDLE_TIMEOUT);

                                    crate::runtime_state::set_client_connected(
                                        session_id.to_string(),
                                        payload.device_id.clone(),
                                        payload.device_name.clone(),
                                        peer_addr.ip().to_string(),
                                    );

                                    let capabilities = vec!["audio_volume", "audio_mute", "app_launch", "system_metrics", "adb_wireless", "screen_share"];
                                    let welcome = WireMessage::welcome(
                                        state.identity.daemon_id,
                                        &state.config.device.resolved_name(),
                                        capabilities,
                                    );
                                    ws.send(Message::Text(serde_json::to_string(&welcome)?.into())).await?;
                                } else {
                                    warn!(peer = %peer_addr, "Pairing token rejected or expired");
                                    reject_auth_and_close(
                                        &mut ws,
                                        &state,
                                        peer_addr.ip(),
                                        "TOKEN_EXPIRED",
                                        "Pairing token is invalid or has expired",
                                        true,
                                    )
                                    .await;
                                    break;
                                }
                            }
                            "hello" => {
                                if let Err(_) = state.check_auth_allowed(&peer_addr.ip()).await {
                                    warn!(peer = %peer_addr, "Hello authentication rejected: IP locked out due to repeated failures");
                                    let err = WireMessage::auth_error("TOO_MANY_REQUESTS", "Too many failed attempts. Temporary lockout in effect.");
                                    ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                    let _ = ws.close(None).await;
                                    break;
                                }

                                let payload: HelloPayload = match wire.payload {
                                    Some(p) => match serde_json::from_value(p) {
                                        Ok(parsed) => parsed,
                                        Err(e) => {
                                            warn!(peer = %peer_addr, error = %e, "Malformed hello payload");
                                            reject_auth_and_close(
                                                &mut ws,
                                                &state,
                                                peer_addr.ip(),
                                                "INVALID_PAYLOAD",
                                                "Invalid hello payload",
                                                true,
                                            )
                                            .await;
                                            break;
                                        }
                                    },
                                    None => {
                                        warn!(peer = %peer_addr, "Missing hello payload");
                                        reject_auth_and_close(
                                            &mut ws,
                                            &state,
                                            peer_addr.ip(),
                                            "INVALID_PAYLOAD",
                                            "Missing hello payload",
                                            true,
                                        )
                                        .await;
                                        break;
                                    }
                                };

                                if payload.protocol_version != CURRENT_PROTOCOL_VERSION {
                                    let err = WireMessage::auth_error("VERSION_MISMATCH", "Incompatible protocol version");
                                    ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                    break;
                                }

                                // Check if trusted_devices.toml was modified externally before authenticating
                                state.reload_trusted_if_modified().await;

                                let is_trusted = {
                                    let trusted_lock = state.trusted.lock().await;
                                    trusted_lock.is_trusted(&payload.device_id, &payload.auth_token)
                                };

                                if is_trusted {
                                    state.record_auth_success(&peer_addr.ip()).await;
                                    *authenticated_device_id = Some(payload.device_id.clone());
                                    event_rx = Some(state.event_tx.subscribe());
                                    idle_sleep.as_mut().reset(tokio::time::Instant::now() + WS_IDLE_TIMEOUT);
                                    crate::runtime_state::set_client_connected(
                                        session_id.to_string(),
                                        payload.device_id.clone(),
                                        payload.client_name.clone(),
                                        peer_addr.ip().to_string(),
                                    );

                                    info!(
                                        client = %payload.client_name,
                                        device_id = %payload.device_id,
                                        "Client authenticated successfully"
                                    );

                                    let capabilities = vec!["audio_volume", "audio_mute", "app_launch", "system_metrics", "adb_wireless", "screen_share"];
                                    let welcome = WireMessage::welcome(
                                        state.identity.daemon_id,
                                        &state.config.device.resolved_name(),
                                        capabilities,
                                    );
                                    ws.send(Message::Text(serde_json::to_string(&welcome)?.into())).await?;
                                } else {
                                    let delay_ms = state.record_auth_failure(peer_addr.ip()).await;
                                    if delay_ms > 0 {
                                        tokio::time::sleep(std::time::Duration::from_millis(delay_ms.min(5000))).await;
                                    }
                                    warn!(device_id = %payload.device_id, "Untrusted client authentication rejected");
                                    let err = WireMessage::auth_error("UNAUTHORIZED", "Device not paired or token revoked");
                                    ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                    break;
                                }
                            }
                            "command" => {
                                if authenticated_device_id.is_none() {
                                    let err = WireMessage::auth_error("UNAUTHORIZED", "Must authenticate with hello first");
                                    ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                    break;
                                }

                                let action = wire.payload
                                    .as_ref()
                                    .and_then(|p| p.get("action").and_then(|a| a.as_str()))
                                    .unwrap_or("unknown");

                                let default_params = serde_json::Value::Null;
                                let params = wire.payload
                                    .as_ref()
                                    .and_then(|p| p.get("params"))
                                    .unwrap_or_else(|| wire.payload.as_ref().unwrap_or(&default_params));

                                let (success, message, data) = if action == "clipboard_set" {
                                    if !state.config.clipboard.enabled {
                                        (false, "Clipboard sync is disabled on desktop".to_string(), None)
                                    } else {
                                        match crate::actions::clipboard::set_clipboard_with_limit(
                                            params,
                                            state.config.clipboard.max_size_bytes,
                                        ).await {
                                            Ok(msg) => (true, msg, None),
                                            Err(err) => (false, err, None),
                                        }
                                    }
                                } else if action == "clipboard_get" {
                                    if !state.config.clipboard.enabled {
                                        (false, "Clipboard sync is disabled on desktop".to_string(), None)
                                    } else {
                                        match crate::actions::clipboard::get_clipboard_data().await {
                                            Ok(val) => (true, "Clipboard retrieved".to_string(), Some(val)),
                                            Err(err) => (false, err, None),
                                        }
                                    }
                                } else {
                                    match crate::actions::execute_action_for_peer(action, params, Some(peer_addr.ip())).await {
                                        Ok(msg) => (true, msg, None),
                                        Err(err) => (false, err, None),
                                    }
                                };

                                let result = WireMessage::command_result_with_data(wire.id, action, success, &message, data);
                                ws.send(Message::Text(serde_json::to_string(&result)?.into())).await?;
                            }
                            other => {
                                warn!(msg_type = other, "Unhandled wire message type");
                            }
                        }
                    }
                    Message::Binary(bytes) => {
                        if authenticated_device_id.is_some() {
                            if bytes.len() <= 4096 {
                                crate::actions::discord::write_phone_mic_chunk(&bytes).await;
                            } else {
                                warn!(peer = %peer_addr, bytes = bytes.len(), "Oversized binary audio chunk rejected (> 4KB)");
                            }
                        }
                    }
                    Message::Ping(data) => {
                        if authenticated_device_id.is_some() {
                            ws.send(Message::Pong(data)).await?;
                        }
                    }
                    Message::Close(_) => {
                        info!(peer = %peer_addr, "Client initiated clean disconnect");
                        break;
                    }
                    _ => {}
                }
            }
        }
    }

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn test_reload_trusted_devices_detects_revocation() {
        let temp_dir = std::env::temp_dir().join(format!("mconnect-server-test-{}", Uuid::new_v4()));
        let _ = std::fs::create_dir_all(&temp_dir);

        let trusted_path = temp_dir.join(TrustedDevices::FILE_NAME);
        let mut trusted = TrustedDevices::default();
        trusted.add_or_update(PairedDevice {
            device_id: "dev-1".to_string(),
            device_name: "Phone 1".to_string(),
            auth_token: "tok-1".to_string(),
            paired_at_unix_secs: 1000,
        });
        trusted.add_or_update(PairedDevice {
            device_id: "dev-2".to_string(),
            device_name: "Phone 2".to_string(),
            auth_token: "tok-2".to_string(),
            paired_at_unix_secs: 2000,
        });
        trusted.save(&trusted_path).unwrap();

        let mtime = std::fs::metadata(&trusted_path).unwrap().modified().unwrap();
        let (event_tx, _) = broadcast::channel(16);
        let (disconnect_tx, mut disconnect_rx) = broadcast::channel(16);

        let state = ServerState {
            identity: Arc::new(DeviceIdentity::new()),
            config: Arc::new(Config::default()),
            config_dir: temp_dir.clone(),
            trusted: Mutex::new(trusted.clone()),
            active_pairing: Mutex::new(None),
            event_tx,
            disconnect_tx,
            last_trusted_mtime: Mutex::new(Some(mtime)),
            auth_failures: Mutex::new(HashMap::new()),
            tls_acceptor: None,
            cert_fingerprint: None,
            pending_pairings: Mutex::new(HashMap::new()),
        };

        // Initially no changes
        let revoked = state.reload_trusted_if_modified().await;
        assert!(revoked.is_empty());

        // Modify file by revoking dev-1 externally
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        trusted.revoke("dev-1");
        trusted.save(&trusted_path).unwrap();

        // Server state detects modification and revoked device
        let revoked = state.reload_trusted_if_modified().await;
        assert_eq!(revoked, vec!["dev-1".to_string()]);

        // Disconnect channel received the revocation broadcast
        let rx_id = disconnect_rx.try_recv().expect("must receive disconnect signal");
        assert_eq!(rx_id, "dev-1");

        // In-memory state now reflects updated trust
        let lock = state.trusted.lock().await;
        assert!(!lock.is_trusted("dev-1", "tok-1"));
        assert!(lock.is_trusted("dev-2", "tok-2"));

        let _ = std::fs::remove_file(&trusted_path);
        let _ = std::fs::remove_dir(&temp_dir);
    }

    #[test]
    fn test_is_trusted_peer_ip() {
        use std::str::FromStr;

        // Loopback
        assert!(is_trusted_peer_ip(&IpAddr::from_str("127.0.0.1").unwrap()));
        assert!(is_trusted_peer_ip(&IpAddr::from_str("::1").unwrap()));

        // Private IPv4 (RFC1918)
        assert!(is_trusted_peer_ip(&IpAddr::from_str("10.0.0.1").unwrap()));
        assert!(is_trusted_peer_ip(&IpAddr::from_str("172.16.5.10").unwrap()));
        assert!(is_trusted_peer_ip(&IpAddr::from_str("192.168.1.100").unwrap()));

        // Link-local
        assert!(is_trusted_peer_ip(&IpAddr::from_str("169.254.1.1").unwrap()));

        // Public WAN IPv4 - must be rejected
        assert!(!is_trusted_peer_ip(&IpAddr::from_str("8.8.8.8").unwrap()));
        assert!(!is_trusted_peer_ip(&IpAddr::from_str("1.1.1.1").unwrap()));
        assert!(!is_trusted_peer_ip(&IpAddr::from_str("142.250.190.46").unwrap()));
    }

    #[tokio::test]
    async fn test_auth_rate_limiting_lockout() {
        use std::str::FromStr;

        let (event_tx, _) = broadcast::channel(16);
        let (disconnect_tx, _) = broadcast::channel(16);
        let ip = IpAddr::from_str("192.168.1.55").unwrap();

        let state = ServerState {
            identity: Arc::new(DeviceIdentity::new()),
            config: Arc::new(Config::default()),
            config_dir: PathBuf::from("/tmp"),
            trusted: Mutex::new(TrustedDevices::default()),
            active_pairing: Mutex::new(None),
            event_tx,
            disconnect_tx,
            last_trusted_mtime: Mutex::new(None),
            auth_failures: Mutex::new(HashMap::new()),
            tls_acceptor: None,
            cert_fingerprint: None,
            pending_pairings: Mutex::new(HashMap::new()),
        };

        // Allowed initially
        assert!(state.check_auth_allowed(&ip).await.is_ok());

        // Fail 4 times (no backoff delay)
        for _ in 0..4 {
            let delay = state.record_auth_failure(ip).await;
            assert_eq!(delay, 0);
        }
        assert!(state.check_auth_allowed(&ip).await.is_ok());

        // 5th failure causes 1000ms delay
        let delay5 = state.record_auth_failure(ip).await;
        assert_eq!(delay5, 1000);

        // Fail until 10th failure -> 60s lockout
        for _ in 5..9 {
            state.record_auth_failure(ip).await;
        }
        let delay10 = state.record_auth_failure(ip).await;
        assert_eq!(delay10, 60_000);

        // Now check_auth_allowed returns Err
        assert!(state.check_auth_allowed(&ip).await.is_err());

        // Successful auth resets failure state
        state.record_auth_success(&ip).await;
        assert!(state.check_auth_allowed(&ip).await.is_ok());
    }

    #[tokio::test]
    async fn test_pending_pairing_approval_and_denial_flow() {
        use std::str::FromStr;

        let (event_tx, _) = broadcast::channel(16);
        let (disconnect_tx, _) = broadcast::channel(16);
        let ip = IpAddr::from_str("192.168.1.100").unwrap();

        let state = ServerState {
            identity: Arc::new(DeviceIdentity::new()),
            config: Arc::new(Config::default()),
            config_dir: PathBuf::from("/tmp"),
            trusted: Mutex::new(TrustedDevices::default()),
            active_pairing: Mutex::new(None),
            event_tx,
            disconnect_tx,
            last_trusted_mtime: Mutex::new(None),
            auth_failures: Mutex::new(HashMap::new()),
            tls_acceptor: None,
            cert_fingerprint: None,
            pending_pairings: Mutex::new(HashMap::new()),
        };

        // Register request
        let (req_id, rx) = state.register_pending_pairing(
            "dev-pixel-9".to_string(),
            "Pixel 9 Pro".to_string(),
            ip,
            60,
        ).await;

        let list = state.list_pending_pairings().await;
        assert_eq!(list.len(), 1);
        assert_eq!(list[0]["request_id"], req_id);

        // Approve
        let ok = state.resolve_pending_pairing(&req_id, true).await;
        assert!(ok);

        let approved = rx.await.unwrap();
        assert!(approved);

        // List is now empty
        let list_after = state.list_pending_pairings().await;
        assert_eq!(list_after.len(), 0);

        // Second registration and denial
        let (req_id2, rx2) = state.register_pending_pairing(
            "dev-pixel-9".to_string(),
            "Pixel 9 Pro".to_string(),
            ip,
            60,
        ).await;

        let ok2 = state.resolve_pending_pairing(&req_id2, false).await;
        assert!(ok2);

        let approved2 = rx2.await.unwrap();
        assert!(!approved2);
    }

    #[tokio::test]
    async fn test_multi_pending_pairing_resolution_preserves_remaining() {
        use std::str::FromStr;

        let (event_tx, _) = broadcast::channel(16);
        let (disconnect_tx, _) = broadcast::channel(16);
        let ip = IpAddr::from_str("192.168.1.100").unwrap();

        let state = ServerState {
            identity: Arc::new(DeviceIdentity::new()),
            config: Arc::new(Config::default()),
            config_dir: PathBuf::from("/tmp"),
            trusted: Mutex::new(TrustedDevices::default()),
            active_pairing: Mutex::new(None),
            event_tx,
            disconnect_tx,
            last_trusted_mtime: Mutex::new(None),
            auth_failures: Mutex::new(HashMap::new()),
            tls_acceptor: None,
            cert_fingerprint: Some("AA:BB:CC".to_string()),
            pending_pairings: Mutex::new(HashMap::new()),
        };

        let (req_id1, _rx1) = state.register_pending_pairing(
            "dev-1".to_string(),
            "Phone 1".to_string(),
            ip,
            60,
        ).await;

        let (req_id2, _rx2) = state.register_pending_pairing(
            "dev-2".to_string(),
            "Phone 2".to_string(),
            ip,
            60,
        ).await;

        assert_eq!(state.list_pending_pairings().await.len(), 2);

        // Resolve first
        assert!(state.resolve_pending_pairing(&req_id1, true).await);

        // One pending remains
        let remaining = state.list_pending_pairings().await;
        assert_eq!(remaining.len(), 1);
        assert_eq!(remaining[0]["device_id"], "dev-2");

        // Resolve first remaining
        let resolved_id = state.resolve_first_pending_pairing(true).await;
        assert_eq!(resolved_id, Some(req_id2));
        assert_eq!(state.list_pending_pairings().await.len(), 0);
    }

    #[test]
    fn test_ws_limits_for_clipboard() {
        // Default 1 MiB clipboard -> exact 1.25 MiB (1_310_720 bytes)
        assert_eq!(ws_limits_for_clipboard(true, 1_048_576), (1_310_720, 1_310_720));

        // Disabled or zero -> 64 KiB control floor
        assert_eq!(ws_limits_for_clipboard(false, 1_048_576), (65_536, 65_536));
        assert_eq!(ws_limits_for_clipboard(true, 0), (65_536, 65_536));

        // Huge misconfiguration -> clamped to 4 MiB hard ceiling
        assert_eq!(ws_limits_for_clipboard(true, 100 * 1024 * 1024), (4 * 1024 * 1024, 4 * 1024 * 1024));
    }

    #[tokio::test]
    async fn test_ws_large_clipboard_error_keeps_session_and_preauth_is_capped() {
        let mut config = Config::default();
        // Keep cap > 16 KiB so the test proves frames > 16 KiB are accepted,
        // while staying small enough that set_clipboard_with_limit rejects before invoking wl-copy.
        config.clipboard.max_size_bytes = 32 * 1024;

        let (event_tx, _) = broadcast::channel(16);
        let (disconnect_tx, _) = broadcast::channel(16);
        let state = Arc::new(ServerState {
            identity: Arc::new(DeviceIdentity::new()),
            config: Arc::new(config),
            config_dir: PathBuf::from("/tmp"),
            trusted: Mutex::new(TrustedDevices::default()),
            active_pairing: Mutex::new(None),
            event_tx,
            disconnect_tx,
            last_trusted_mtime: Mutex::new(None),
            auth_failures: Mutex::new(HashMap::new()),
            tls_acceptor: None,
            cert_fingerprint: None,
            pending_pairings: Mutex::new(HashMap::new()),
        });

        // 1. Authenticated single frame > 16 KiB returns app-level error without dropping WS
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_state = Arc::clone(&state);
        let server_task = tokio::spawn(async move {
            let (stream, peer) = listener.accept().await.unwrap();
            let mut auth_id = Some("test-device".to_string());
            let _ = run_ws_session(MaybeTlsStream::Plain(stream), peer, server_state, "test-session", &mut auth_id).await;
        });

        let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}")).await.unwrap();
        let oversized_text = "x".repeat(32 * 1024 + 1);
        let cmd = serde_json::json!({
            "type": "command",
            "id": "clip-big-1",
            "payload": {
                "action": "clipboard_set",
                "params": {
                    "text": oversized_text,
                    "timestamp": 1715421234567u64,
                }
            }
        });
        client.send(Message::Text(cmd.to_string().into())).await.unwrap();

        let resp_msg = client.next().await.expect("expected result").expect("ws must stay open");
        let resp_json: serde_json::Value = serde_json::from_str(resp_msg.to_text().unwrap()).unwrap();
        assert_eq!(resp_json["type"], "result");
        assert_eq!(resp_json["id"], "clip-big-1");
        assert_eq!(resp_json["payload"]["success"], false);
        assert!(
            resp_json["payload"]["message"].as_str().unwrap_or("").contains("exceeds maximum size"),
            "unexpected message: {resp_json}"
        );

        // Verify socket is still alive with a ping -> pong round-trip
        let ping = serde_json::json!({ "type": "ping", "id": "p-1" });
        client.send(Message::Text(ping.to_string().into())).await.unwrap();
        let pong_msg = client.next().await.expect("expected pong").expect("ws must stay open");
        let pong_json: serde_json::Value = serde_json::from_str(pong_msg.to_text().unwrap()).unwrap();
        assert_eq!(pong_json["type"], "pong");
        assert_eq!(pong_json["id"], "p-1");

        let _ = client.close(None).await;
        server_task.await.unwrap();

        // 2. Unauthenticated oversized frame (> 64 KiB) receives auth_error PAYLOAD_TOO_LARGE and closes
        let listener2 = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr2 = listener2.local_addr().unwrap();
        let server_state2 = Arc::clone(&state);
        let server_task2 = tokio::spawn(async move {
            let (stream, peer) = listener2.accept().await.unwrap();
            let mut auth_id = None;
            let _ = run_ws_session(MaybeTlsStream::Plain(stream), peer, server_state2, "test-session-2", &mut auth_id).await;
        });

        let (mut unauth_client, _) = tokio_tungstenite::connect_async(format!("ws://{addr2}")).await.unwrap();
        let too_big_preauth = "a".repeat(PRE_AUTH_MAX_TEXT_BYTES + 1024);
        unauth_client.send(Message::Text(too_big_preauth.into())).await.unwrap();

        let err_msg = unauth_client.next().await.expect("expected auth_error").expect("valid ws message");
        let err_json: serde_json::Value = serde_json::from_str(err_msg.to_text().unwrap()).unwrap();
        assert_eq!(err_json["type"], "auth_error");
        assert_eq!(err_json["payload"]["code"], "PAYLOAD_TOO_LARGE");

        server_task2.await.unwrap();
    }

    fn make_test_server_state(config: Config, config_dir: PathBuf, trusted: TrustedDevices) -> Arc<ServerState> {
        let (event_tx, _) = broadcast::channel(16);
        let (disconnect_tx, _) = broadcast::channel(16);
        Arc::new(ServerState {
            identity: Arc::new(DeviceIdentity::new()),
            config: Arc::new(config),
            config_dir,
            trusted: Mutex::new(trusted),
            active_pairing: Mutex::new(None),
            event_tx,
            disconnect_tx,
            last_trusted_mtime: Mutex::new(None),
            auth_failures: Mutex::new(HashMap::new()),
            tls_acceptor: None,
            cert_fingerprint: None,
            pending_pairings: Mutex::new(HashMap::new()),
        })
    }

    #[tokio::test]
    async fn test_bind_fails_closed_when_tls_identity_is_invalid() {
        let temp_dir = std::env::temp_dir().join(format!("mconnect-tls-fail-test-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&temp_dir).unwrap();
        // Make cert.pem and key.pem directories so load_or_generate_tls_identity deterministically
        // returns Err even under privileged users or permissive filesystems.
        std::fs::create_dir(temp_dir.join(crate::tls::CERT_FILE_NAME)).unwrap();
        std::fs::create_dir(temp_dir.join(crate::tls::KEY_FILE_NAME)).unwrap();

        let mut config = Config::default();
        config.server.tls_enabled = true;
        config.server.bind_address = "127.0.0.1".to_string();
        config.server.port = 0;

        let res = DeckServer::bind(
            Arc::new(config),
            Arc::new(DeviceIdentity::new()),
            temp_dir.clone(),
        )
        .await;

        let _ = std::fs::remove_dir_all(&temp_dir);
        assert!(
            matches!(res, Err(ServerError::Tls(_))),
            "expected ServerError::Tls when TLS identity cannot be loaded"
        );
    }

    #[tokio::test]
    async fn test_malformed_unauth_json_and_payloads_return_auth_error_close_and_rate_limit() {
        let state = make_test_server_state(
            Config::default(),
            PathBuf::from("/tmp"),
            TrustedDevices::default(),
        );

        let bad_messages = vec![
            "{not-json".to_string(),
            serde_json::json!({ "type": "pair_request", "id": "pr-1" }).to_string(),
            serde_json::json!({ "type": "pair_request", "id": "pr-2", "payload": { "bad": 1 } }).to_string(),
            serde_json::json!({ "type": "hello", "id": "h-1" }).to_string(),
            serde_json::json!({ "type": "hello", "id": "h-2", "payload": { "protocol_version": "wrong" } }).to_string(),
        ];

        for (idx, raw) in bad_messages.into_iter().enumerate() {
            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let addr = listener.local_addr().unwrap();
            let server_state = Arc::clone(&state);
            let server_task = tokio::spawn(async move {
                let (stream, peer) = listener.accept().await.unwrap();
                let mut auth_id = None;
                let _ = run_ws_session(MaybeTlsStream::Plain(stream), peer, server_state, "test-session", &mut auth_id).await;
            });

            let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}")).await.unwrap();
            client.send(Message::Text(raw.into())).await.unwrap();

            let err_msg = client
                .next()
                .await
                .unwrap_or_else(|| panic!("case {idx}: expected auth_error"))
                .unwrap_or_else(|e| panic!("case {idx}: expected valid ws msg, got {e}"));
            let err_json: serde_json::Value = serde_json::from_str(err_msg.to_text().unwrap()).unwrap();
            assert_eq!(err_json["type"], "auth_error", "case {idx}: {err_json}");
            assert_eq!(err_json["payload"]["code"], "INVALID_PAYLOAD", "case {idx}: {err_json}");

            // Server must initiate close immediately after auth_error
            match client.next().await {
                None | Some(Ok(Message::Close(_))) => {}
                other => panic!("case {idx}: expected socket close, got {other:?}"),
            }

            server_task.await.unwrap();
        }

        let loopback: IpAddr = "127.0.0.1".parse().unwrap();
        let failures = state.auth_failures.lock().await;
        assert_eq!(failures.get(&loopback).map(|(c, _)| *c), Some(5));
    }

    #[tokio::test]
    async fn test_denied_pairing_sends_auth_error_and_closes_socket() {
        let temp_dir = std::env::temp_dir().join(format!("mconnect-deny-test-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&temp_dir).unwrap();

        let mut config = Config::default();
        config.security.require_approval = true;
        config.security.pairing_timeout_secs = 2;

        let state = make_test_server_state(config, temp_dir.clone(), TrustedDevices::default());
        let session = PairingSession::new(
            "127.0.0.1:0".to_string(),
            Uuid::new_v4(),
            "daemon-test".to_string(),
            60,
            None,
        );
        let token = session.payload.pairing_token.clone();
        *state.active_pairing.lock().await = Some(session);

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_state = Arc::clone(&state);
        let server_task = tokio::spawn(async move {
            let (stream, peer) = listener.accept().await.unwrap();
            let mut auth_id = None;
            let _ = run_ws_session(MaybeTlsStream::Plain(stream), peer, server_state, "test-session", &mut auth_id).await;
        });

        // Explicitly deny as soon as pending request is registered (avoids waiting full timeout)
        let deny_state = Arc::clone(&state);
        let deny_task = tokio::spawn(async move {
            for _ in 0..50 {
                if deny_state.resolve_first_pending_pairing(false).await.is_some() {
                    return true;
                }
                tokio::time::sleep(std::time::Duration::from_millis(10)).await;
            }
            false
        });

        let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}")).await.unwrap();
        let req = serde_json::json!({
            "type": "pair_request",
            "id": "pr-deny-1",
            "payload": {
                "pairing_token": token,
                "device_id": "dev-deny",
                "device_name": "Test Phone"
            }
        });
        client.send(Message::Text(req.to_string().into())).await.unwrap();

        let reply = client.next().await.expect("expected auth_error").expect("valid ws frame");
        let reply_json: serde_json::Value = serde_json::from_str(reply.to_text().unwrap()).unwrap();
        assert_eq!(reply_json["type"], "auth_error");
        assert_eq!(reply_json["payload"]["code"], "PAIRING_DENIED");

        match client.next().await {
            None | Some(Ok(Message::Close(_))) => {}
            other => panic!("expected socket close after PAIRING_DENIED, got {other:?}"),
        }

        assert!(deny_task.await.unwrap());
        server_task.await.unwrap();
        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[tokio::test]
    async fn test_event_rx_subscribed_only_after_auth() {
        let mut trusted = TrustedDevices::default();
        trusted.add_or_update(PairedDevice {
            device_id: "dev-auth".to_string(),
            device_name: "Auth Phone".to_string(),
            auth_token: "tok-auth".to_string(),
            paired_at_unix_secs: 1000,
        });

        let temp_dir = std::env::temp_dir().join(format!("mconnect-event-gate-test-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&temp_dir).unwrap();
        let state = make_test_server_state(Config::default(), temp_dir.clone(), trusted);

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_state = Arc::clone(&state);
        let server_task = tokio::spawn(async move {
            let (stream, peer) = listener.accept().await.unwrap();
            let mut auth_id = None;
            let _ = run_ws_session(MaybeTlsStream::Plain(stream), peer, server_state, "test-session", &mut auth_id).await;
        });

        let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}")).await.unwrap();
        // Give server loop a moment to start while unauthenticated; event_tx must remain unsubscribed
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        assert_eq!(state.event_tx.receiver_count(), 0);

        // Authenticate via hello
        let hello = serde_json::json!({
            "type": "hello",
            "id": "h-auth",
            "payload": {
                "protocol_version": CURRENT_PROTOCOL_VERSION,
                "device_id": "dev-auth",
                "client_name": "Auth Phone",
                "auth_token": "tok-auth"
            }
        });
        client.send(Message::Text(hello.to_string().into())).await.unwrap();
        let welcome = client.next().await.expect("expected welcome").expect("valid ws frame");
        let welcome_json: serde_json::Value = serde_json::from_str(welcome.to_text().unwrap()).unwrap();
        assert_eq!(welcome_json["type"], "welcome");
        assert_eq!(state.event_tx.receiver_count(), 1);

        // Verify broadcast event is delivered post-auth
        let evt = WireMessage {
            msg_type: "event".to_string(),
            id: None,
            payload: Some(serde_json::json!({ "event_type": "test_event", "data": { "ok": true } })),
        };
        state.event_tx.send(evt).unwrap();
        let rx_msg = client.next().await.expect("expected event").expect("valid ws frame");
        let rx_json: serde_json::Value = serde_json::from_str(rx_msg.to_text().unwrap()).unwrap();
        assert_eq!(rx_json["type"], "event");
        assert_eq!(rx_json["payload"]["event_type"], "test_event");

        let _ = client.close(None).await;
        server_task.await.unwrap();
        assert_eq!(state.event_tx.receiver_count(), 0);
        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[tokio::test]
    async fn test_unauth_ping_rejected_and_closes_socket() {
        let state = make_test_server_state(
            Config::default(),
            PathBuf::from("/tmp"),
            TrustedDevices::default(),
        );
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_state = Arc::clone(&state);
        let server_task = tokio::spawn(async move {
            let (stream, peer) = listener.accept().await.unwrap();
            let mut auth_id = None;
            let _ = run_ws_session(MaybeTlsStream::Plain(stream), peer, server_state, "test-session", &mut auth_id).await;
        });

        let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}")).await.unwrap();
        let ping = serde_json::json!({ "type": "ping", "id": "p-unauth" });
        client.send(Message::Text(ping.to_string().into())).await.unwrap();

        let err_msg = client.next().await.expect("expected auth_error").expect("valid ws frame");
        let err_json: serde_json::Value = serde_json::from_str(err_msg.to_text().unwrap()).unwrap();
        assert_eq!(err_json["type"], "auth_error");
        assert_eq!(err_json["payload"]["code"], "UNAUTHORIZED");

        match client.next().await {
            None | Some(Ok(Message::Close(_))) => {}
            other => panic!("expected socket close after unauth ping, got {other:?}"),
        }

        server_task.await.unwrap();
    }

    #[tokio::test]
    async fn test_reload_trusted_devices_keeps_old_mtime_on_parse_failure() {
        let temp_dir = std::env::temp_dir().join(format!("mconnect-mtime-test-{}", Uuid::new_v4()));
        std::fs::create_dir_all(&temp_dir).unwrap();
        let trusted_path = temp_dir.join(TrustedDevices::FILE_NAME);

        let mut trusted = TrustedDevices::default();
        trusted.add_or_update(PairedDevice {
            device_id: "dev-keep".to_string(),
            device_name: "Keep Phone".to_string(),
            auth_token: "tok-keep".to_string(),
            paired_at_unix_secs: 1000,
        });
        trusted.save(&trusted_path).unwrap();
        let initial_mtime = std::fs::metadata(&trusted_path).unwrap().modified().unwrap();

        let state = make_test_server_state(Config::default(), temp_dir.clone(), trusted);
        *state.last_trusted_mtime.lock().await = Some(initial_mtime);

        // Write corrupt TOML with newer mtime
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        std::fs::write(&trusted_path, "this is not valid toml = [[[").unwrap();
        let revoked = state.reload_trusted_if_modified().await;
        assert!(revoked.is_empty());
        // Cached mtime MUST remain initial_mtime so the next tick retries
        assert_eq!(*state.last_trusted_mtime.lock().await, Some(initial_mtime));
        // Existing trusted list must remain untouched
        assert!(state.trusted.lock().await.is_trusted("dev-keep", "tok-keep"));

        // Replace with valid TOML revoking dev-keep (even without advancing mtime further)
        TrustedDevices::default().save(&trusted_path).unwrap();
        let revoked2 = state.reload_trusted_if_modified().await;
        assert_eq!(revoked2, vec!["dev-keep".to_string()]);
        assert!(!state.trusted.lock().await.is_trusted("dev-keep", "tok-keep"));

        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[tokio::test]
    async fn test_control_socket_rejects_invalid_json_and_times_out() {
        use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};

        let state = make_test_server_state(
            Config::default(),
            PathBuf::from("/tmp"),
            TrustedDevices::default(),
        );
        let (server_stream, client_stream) = tokio::net::UnixStream::pair().unwrap();
        let task = tokio::spawn(handle_control_client(
            server_stream,
            Arc::clone(&state),
            std::time::Duration::from_millis(120),
        ));

        let (reader, mut writer) = client_stream.into_split();
        let mut lines = BufReader::new(reader).lines();

        // 1. Invalid JSON receives structured error JSON instead of hanging silently
        writer.write_all(b"{bad json\n").await.unwrap();
        let err_line = lines.next_line().await.unwrap().expect("expected error line");
        let err_json: serde_json::Value = serde_json::from_str(&err_line).unwrap();
        assert_eq!(err_json["status"], "error");
        assert_eq!(err_json["message"], "Invalid JSON request");

        // 2. Subsequent valid command on same socket still succeeds
        writer.write_all(b"{\"action\":\"list_pending\"}\n").await.unwrap();
        let ok_line = lines.next_line().await.unwrap().expect("expected ok line");
        let ok_json: serde_json::Value = serde_json::from_str(&ok_line).unwrap();
        assert_eq!(ok_json["status"], "ok");

        // 3. Idle client hits read timeout and receives timeout error JSON then closes
        let timeout_line = lines.next_line().await.unwrap().expect("expected timeout line");
        let timeout_json: serde_json::Value = serde_json::from_str(&timeout_line).unwrap();
        assert_eq!(timeout_json["status"], "error");
        assert_eq!(timeout_json["message"], "Read timeout");
        assert!(lines.next_line().await.unwrap().is_none());

        task.await.unwrap();
    }

    #[tokio::test]
    async fn test_clipboard_get_returns_structured_data() {
        let result = WireMessage::command_result_with_data(
            Some("clip-get-1".to_string()),
            "clipboard_get",
            true,
            "Clipboard retrieved",
            Some(serde_json::json!({ "text": "hello", "timestamp": 1715421235000u64 })),
        );
        let json = serde_json::to_value(&result).unwrap();
        assert_eq!(json["type"], "result");
        assert_eq!(json["id"], "clip-get-1");
        assert_eq!(json["payload"]["action"], "clipboard_get");
        assert_eq!(json["payload"]["success"], true);
        assert_eq!(json["payload"]["message"], "Clipboard retrieved");
        assert_eq!(json["payload"]["data"]["text"], "hello");
        assert_eq!(json["payload"]["data"]["timestamp"], 1715421235000u64);

        let without_data = WireMessage::command_result(
            Some("cmd-1".to_string()),
            "audio_mute_toggle",
            true,
            "Toggled",
        );
        let json_plain = serde_json::to_value(&without_data).unwrap();
        assert!(json_plain["payload"].get("data").is_none());
    }
}

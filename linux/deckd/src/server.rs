use crate::config::Config;
use crate::identity::DeviceIdentity;
use crate::pairing::{PairedDevice, PairingSession, TrustedDevices};
use crate::protocol::{HelloPayload, PairRequestPayload, WireMessage, CURRENT_PROTOCOL_VERSION};
use futures_util::{SinkExt, StreamExt};
use std::net::SocketAddr;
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
}

pub struct ServerState {
    pub identity: Arc<DeviceIdentity>,
    pub config: Arc<Config>,
    pub config_dir: PathBuf,
    pub trusted: Mutex<TrustedDevices>,
    pub active_pairing: Mutex<Option<PairingSession>>,
    pub event_tx: broadcast::Sender<WireMessage>,
    pub connected_count: Arc<std::sync::Mutex<usize>>,
    pub last_device_name: Arc<std::sync::Mutex<Option<String>>>,
    pub tray_handle: std::sync::Mutex<Option<ksni::Handle<crate::tray::DeckTray>>>,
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
        let bind_addr = format!("{}:{}", config.server.bind_address, config.server.port);
        let listener = TcpListener::bind(&bind_addr).await?;

        let (trusted, _) = TrustedDevices::load_or_create(&config_dir).unwrap_or_default();
        let (event_tx, _) = broadcast::channel(64);

        let state = Arc::new(ServerState {
            identity,
            config,
            config_dir,
            trusted: Mutex::new(trusted),
            active_pairing: Mutex::new(None),
            event_tx,
            connected_count: Arc::new(std::sync::Mutex::new(0)),
            last_device_name: Arc::new(std::sync::Mutex::new(None)),
            tray_handle: std::sync::Mutex::new(None),
        });

        info!(address = %bind_addr, "WebSocket server listening");

        Ok(Self { state, listener })
    }

    pub fn event_sender(&self) -> broadcast::Sender<WireMessage> {
        self.state.event_tx.clone()
    }

    pub fn connected_count(&self) -> Arc<std::sync::Mutex<usize>> {
        Arc::clone(&self.state.connected_count)
    }

    pub fn last_device_name(&self) -> Arc<std::sync::Mutex<Option<String>>> {
        Arc::clone(&self.state.last_device_name)
    }

    pub fn set_tray_handle(&self, handle: ksni::Handle<crate::tray::DeckTray>) {
        *self.state.tray_handle.lock().unwrap() = Some(handle);
    }

    #[allow(dead_code)]
    pub fn state(&self) -> Arc<ServerState> {
        Arc::clone(&self.state)
    }

    pub async fn run(self) {
        loop {
            match self.listener.accept().await {
                Ok((stream, peer_addr)) => {
                    let state = Arc::clone(&self.state);
                    tokio::spawn(async move {
                        if let Err(e) = handle_connection(stream, peer_addr, state).await {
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

async fn handle_connection(
    stream: tokio::net::TcpStream,
    peer_addr: SocketAddr,
    state: Arc<ServerState>,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let mut ws = tokio_tungstenite::accept_async(stream).await?;
    info!(peer = %peer_addr, "WebSocket handshake completed");

    let mut authenticated_device_id: Option<String> = None;
    let mut event_rx = state.event_tx.subscribe();

    loop {
        tokio::select! {
            // Outgoing broadcast events
            Ok(event_msg) = event_rx.recv() => {
                if authenticated_device_id.is_some() {
                    let json = serde_json::to_string(&event_msg)?;
                    ws.send(Message::Text(json.into())).await?;
                }
            }
            // Incoming client messages
            msg_opt = ws.next() => {
                let msg = match msg_opt {
                    Some(Ok(m)) => m,
                    Some(Err(e)) => return Err(Box::new(e)),
                    None => break, // Connection closed
                };

                match msg {
                    Message::Text(text) => {
                        let wire: WireMessage = match serde_json::from_str(&text) {
                            Ok(w) => w,
                            Err(e) => {
                                warn!(peer = %peer_addr, error = %e, "Invalid JSON message received");
                                continue;
                            }
                        };

                        match wire.msg_type.as_str() {
                            "ping" => {
                                let pong = WireMessage::pong(wire.id);
                                let json = serde_json::to_string(&pong)?;
                                ws.send(Message::Text(json.into())).await?;
                            }
                            "pair_request" => {
                                let payload: PairRequestPayload = match wire.payload {
                                    Some(p) => serde_json::from_value(p)?,
                                    None => {
                                        let err = WireMessage::auth_error("INVALID_PAYLOAD", "Missing pair payload");
                                        ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                        continue;
                                    }
                                };

                                let is_token_valid = {
                                    let mut pairing_lock = state.active_pairing.lock().await;
                                    let mut valid = false;
                                    if let Some(session) = &*pairing_lock {
                                        valid = !session.is_expired() && session.payload.pairing_token == payload.pairing_token;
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
                                            valid = !file_session.is_expired() && file_session.payload.pairing_token == payload.pairing_token;
                                            if valid {
                                                let _ = std::fs::remove_file(&pairing_file);
                                            }
                                        }
                                    }
                                    valid
                                };

                                if is_token_valid {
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

                                    info!(
                                        device = %payload.device_name,
                                        device_id = %payload.device_id,
                                        "Pairing successful and approved"
                                    );

                                    let reply = WireMessage::pair_response(wire.id, "approved", &permanent_token);
                                    ws.send(Message::Text(serde_json::to_string(&reply)?.into())).await?;
                                    authenticated_device_id = Some(payload.device_id.clone());

                                    {
                                        *state.connected_count.lock().unwrap() += 1;
                                        *state.last_device_name.lock().unwrap() = Some(payload.device_name.clone());
                                    }
                                    crate::runtime_state::set_client_connected(
                                        payload.device_id.clone(),
                                        payload.device_name.clone(),
                                        peer_addr.ip().to_string(),
                                    );
                                    let maybe_tray = state.tray_handle.lock().unwrap().clone();
                                    if let Some(h) = maybe_tray {
                                        let _ = h.update(|_| {}).await;
                                    }

                                    let capabilities = vec!["audio_volume", "audio_mute", "app_launch", "system_metrics"];
                                    let welcome = WireMessage::welcome(
                                        state.identity.daemon_id,
                                        &state.config.device.resolved_name(),
                                        capabilities,
                                    );
                                    ws.send(Message::Text(serde_json::to_string(&welcome)?.into())).await?;
                                } else {
                                    warn!(peer = %peer_addr, "Pairing token rejected or expired");
                                    let err = WireMessage::auth_error("TOKEN_EXPIRED", "Pairing token is invalid or has expired");
                                    ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                }
                            }
                            "hello" => {
                                let payload: HelloPayload = match wire.payload {
                                    Some(p) => serde_json::from_value(p)?,
                                    None => {
                                        let err = WireMessage::auth_error("INVALID_PAYLOAD", "Missing hello payload");
                                        ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                        break;
                                    }
                                };

                                if payload.protocol_version != CURRENT_PROTOCOL_VERSION {
                                    let err = WireMessage::auth_error("VERSION_MISMATCH", "Incompatible protocol version");
                                    ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                    break;
                                }

                                let is_trusted = {
                                    let trusted_lock = state.trusted.lock().await;
                                    trusted_lock.is_trusted(&payload.device_id, &payload.auth_token)
                                };

                                if is_trusted {
                                    authenticated_device_id = Some(payload.device_id.clone());
                                    {
                                        *state.connected_count.lock().unwrap() += 1;
                                        *state.last_device_name.lock().unwrap() = Some(payload.client_name.clone());
                                    }
                                    crate::runtime_state::set_client_connected(
                                        payload.device_id.clone(),
                                        payload.client_name.clone(),
                                        peer_addr.ip().to_string(),
                                    );
                                    let maybe_tray = state.tray_handle.lock().unwrap().clone();
                                    if let Some(h) = maybe_tray {
                                        let _ = h.update(|_| {}).await;
                                    }

                                    info!(
                                        client = %payload.client_name,
                                        device_id = %payload.device_id,
                                        "Client authenticated successfully"
                                    );

                                    let capabilities = vec!["audio_volume", "audio_mute", "app_launch", "system_metrics"];
                                    let welcome = WireMessage::welcome(
                                        state.identity.daemon_id,
                                        &state.config.device.resolved_name(),
                                        capabilities,
                                    );
                                    ws.send(Message::Text(serde_json::to_string(&welcome)?.into())).await?;
                                } else {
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

                                let (success, message) = match crate::actions::execute_action(action, params).await {
                                    Ok(msg) => (true, msg),
                                    Err(err) => (false, err),
                                };

                                let result = WireMessage::command_result(wire.id, action, success, &message);
                                ws.send(Message::Text(serde_json::to_string(&result)?.into())).await?;
                            }
                            other => {
                                warn!(msg_type = other, "Unhandled wire message type");
                            }
                        }
                    }
                    Message::Binary(bytes) => {
                        if authenticated_device_id.is_some() {
                            crate::actions::discord::write_phone_mic_chunk(&bytes).await;
                        }
                    }
                    Message::Ping(data) => {
                        ws.send(Message::Pong(data)).await?;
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

    if authenticated_device_id.is_some() {
        crate::actions::discord::reconcile_client_disconnect().await;
        crate::actions::camera::reconcile_client_disconnect().await;
        crate::actions::notifications::reconcile_client_disconnect().await;
        {
            let mut count = state.connected_count.lock().unwrap();
            *count = count.saturating_sub(1);
            if *count == 0 {
                *state.last_device_name.lock().unwrap() = None;
            }
        }
        crate::runtime_state::set_client_disconnected();
        let maybe_tray = state.tray_handle.lock().unwrap().clone();
        if let Some(h) = maybe_tray {
            let _ = h.update(|_| {}).await;
        }
    }

    info!(peer = %peer_addr, device_id = ?authenticated_device_id, "Client disconnected");
    Ok(())
}

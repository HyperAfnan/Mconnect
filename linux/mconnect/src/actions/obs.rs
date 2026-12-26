#![allow(clippy::collapsible_if)]

use crate::config::ObsConfig;
use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::process::Stdio;
use std::sync::{Arc, RwLock};
use std::time::{Duration, Instant};
use tokio::process::Command;
use tokio::sync::{mpsc, oneshot, watch};
use tokio::task::JoinHandle;
use tokio_tungstenite::connect_async;
use tokio_tungstenite::tungstenite::Message;
use tracing::{debug, info, warn};

const OBS_CONNECT_TIMEOUT: Duration = Duration::from_secs(2);
const OBS_REQUEST_TIMEOUT: Duration = Duration::from_secs(2);
const OBS_BACKOFF_INITIAL: Duration = Duration::from_secs(2);
const OBS_BACKOFF_MAX: Duration = Duration::from_secs(30);
const NIRI_CMD_TIMEOUT: Duration = Duration::from_secs(2);
const OBS_CMD_QUEUE_CAPACITY: usize = 32;

/// OBS WebSocket v5 event subscription bitmask:
/// `Scenes (1 << 2) | Outputs (1 << 6) | SceneItems (1 << 7) = 196`
pub const OBS_EVENT_SUBSCRIPTIONS: u64 = (1 << 2) | (1 << 6) | (1 << 7);

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
pub struct ObsSourceItem {
    pub id: i64,
    pub name: String,
    pub enabled: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
pub struct ObsState {
    pub is_running: bool,
    pub current_scene: Option<String>,
    pub scenes: Vec<String>,
    pub sources: Vec<ObsSourceItem>,
    pub is_recording: bool,
    pub is_virtual_cam: bool,
}

enum ObsCommand {
    Request {
        req_type: String,
        req_data: Option<serde_json::Value>,
        reply: oneshot::Sender<Result<serde_json::Value, String>>,
    },
}

enum InternalRefreshKind {
    SceneList,
    SceneItems(String),
    RecordStatus,
    VirtualCamStatus,
}

enum PendingKind {
    External(oneshot::Sender<Result<serde_json::Value, String>>),
    Internal(InternalRefreshKind),
}

struct PendingRequest {
    sent_at: Instant,
    kind: PendingKind,
}

struct ObsClientHandle {
    #[allow(dead_code)]
    state_rx: watch::Receiver<ObsState>,
    cmd_tx: mpsc::Sender<ObsCommand>,
}

/// Owns the supervised OBS WebSocket v5 client handle (no global singleton).
#[derive(Default)]
pub struct ObsService {
    client: RwLock<Option<ObsClientHandle>>,
}

impl ObsService {
    pub fn new() -> Self {
        Self::default()
    }

    /// Returns the latest cached OBS state synchronously without blocking or network I/O.
    #[allow(dead_code)]
    pub fn get_cached_obs_state(&self) -> ObsState {
        let slot = self.client.read().unwrap_or_else(|e| e.into_inner());
        slot.as_ref()
            .map(|h| h.state_rx.borrow().clone())
            .unwrap_or_default()
    }

    /// Spawns the single supervised OBS WebSocket v5 client task.
    /// Returns `None` if `[obs].enabled` is `false`.
    pub fn spawn_supervisor(
        self: &Arc<Self>,
        config: ObsConfig,
        state_watch: crate::channels::StateWatchers,
    ) -> Option<JoinHandle<()>> {
        if !config.enabled {
            info!("OBS WebSocket supervisor disabled via config ([obs].enabled = false)");
            let mut slot = self.client.write().unwrap_or_else(|e| e.into_inner());
            *slot = None;
            return None;
        }

        if let Err(e) = config.validate_url() {
            warn!(error = %e, "OBS WebSocket supervisor not started");
            let mut slot = self.client.write().unwrap_or_else(|e| e.into_inner());
            *slot = None;
            return None;
        }

        if config.is_non_loopback_plaintext() {
            warn!(
                url = %config.websocket_url,
                "OBS WebSocket URL uses plaintext ws:// over a non-loopback host; consider wss://"
            );
        }

        let (state_tx, state_rx) = watch::channel(ObsState::default());
        let (cmd_tx, cmd_rx) = mpsc::channel(OBS_CMD_QUEUE_CAPACITY);

        {
            let mut slot = self.client.write().unwrap_or_else(|e| e.into_inner());
            *slot = Some(ObsClientHandle { state_rx, cmd_tx });
        }

        let svc = Arc::clone(self);
        Some(tokio::spawn(async move {
            run_obs_supervisor_loop(config, state_watch, state_tx, cmd_rx).await;
            let mut slot = svc.client.write().unwrap_or_else(|e| e.into_inner());
            *slot = None;
        }))
    }

    async fn send_command(
        &self,
        req_type: &str,
        req_data: Option<serde_json::Value>,
    ) -> Result<serde_json::Value, String> {
        let cmd_tx = {
            let slot = self.client.read().unwrap_or_else(|e| e.into_inner());
            slot.as_ref()
                .map(|h| h.cmd_tx.clone())
                .ok_or_else(|| "OBS WebSocket client is not running".to_string())?
        };

        let (reply_tx, reply_rx) = oneshot::channel();
        cmd_tx
            .try_send(ObsCommand::Request {
                req_type: req_type.to_string(),
                req_data,
                reply: reply_tx,
            })
            .map_err(|e| match e {
                mpsc::error::TrySendError::Full(_) => "OBS command queue is full".to_string(),
                mpsc::error::TrySendError::Closed(_) => {
                    "OBS WebSocket client is not running".to_string()
                }
            })?;

        tokio::time::timeout(OBS_REQUEST_TIMEOUT, reply_rx)
            .await
            .map_err(|_| format!("OBS request '{req_type}' timed out after 2s"))?
            .map_err(|_| "OBS WebSocket request cancelled".to_string())?
    }

    pub async fn set_current_scene(&self, scene_name: &str) -> Result<String, String> {
        let data = serde_json::json!({ "sceneName": scene_name });
        self.send_command("SetCurrentProgramScene", Some(data)).await?;
        info!(scene = %scene_name, "Switched OBS active scene");
        Ok(format!("Switched scene to '{}'", scene_name))
    }

    pub async fn toggle_record(&self) -> Result<String, String> {
        let resp = self.send_command("ToggleRecord", None).await?;
        let active = resp
            .get("outputActive")
            .and_then(|v| v.as_bool())
            .unwrap_or(false);
        info!(recording = active, "Toggled OBS recording");
        Ok(if active {
            "Recording started".to_string()
        } else {
            "Recording stopped".to_string()
        })
    }

    pub async fn toggle_virtual_cam(&self) -> Result<String, String> {
        let resp = self.send_command("ToggleVirtualCam", None).await?;
        let active = resp
            .get("outputActive")
            .and_then(|v| v.as_bool())
            .unwrap_or(false);
        info!(virtual_cam = active, "Toggled OBS virtual camera");
        Ok(if active {
            "Virtual camera started".to_string()
        } else {
            "Virtual camera stopped".to_string()
        })
    }

    pub async fn toggle_source(
        &self,
        scene: &str,
        item_id: i64,
        enabled: bool,
    ) -> Result<String, String> {
        let data = serde_json::json!({
            "sceneName": scene,
            "sceneItemId": item_id,
            "sceneItemEnabled": enabled,
        });
        self.send_command("SetSceneItemEnabled", Some(data)).await?;
        info!(scene = %scene, item_id, enabled, "Toggled OBS scene item");
        Ok(format!(
            "Source {} {}",
            item_id,
            if enabled { "shown" } else { "hidden" }
        ))
    }
}

/// Computes the OBS WebSocket v5 authentication response:
/// `base64(sha256(base64(sha256(password + salt)) + challenge))`
pub fn compute_obs_auth(password: &str, salt: &str, challenge: &str) -> String {
    let mut secret_hasher = Sha256::new();
    secret_hasher.update(password.as_bytes());
    secret_hasher.update(salt.as_bytes());
    let secret = super::discord::encode_base64(&secret_hasher.finalize());

    let mut auth_hasher = Sha256::new();
    auth_hasher.update(secret.as_bytes());
    auth_hasher.update(challenge.as_bytes());
    super::discord::encode_base64(&auth_hasher.finalize())
}

/// Matches OBS Studio across native, renamed, Flatpak, and AppImage launches without
/// false-matching unrelated tools like `obsidian` or `observer`.
pub fn matches_obs_process(comm: &str, cmdline: &[u8]) -> bool {
    let comm_lc = comm.trim().to_ascii_lowercase();
    if matches!(comm_lc.as_str(), "obs" | "obs64" | "obs-studio") {
        return true;
    }

    for raw_arg in cmdline.split(|&b| b == 0) {
        if raw_arg.is_empty() {
            continue;
        }
        let arg = String::from_utf8_lossy(raw_arg);
        let arg_lc = arg.to_ascii_lowercase();
        let base = arg_lc.rsplit('/').next().unwrap_or(&arg_lc);

        if matches!(
            base,
            "obs" | "obs64" | "obs-studio" | "com.obsproject.studio"
        ) {
            return true;
        }
        if base.ends_with(".appimage")
            && (base.starts_with("obs-") || base.starts_with("obs_") || base.contains("obs-studio"))
        {
            return true;
        }
    }

    false
}

pub fn is_obs_running() -> bool {
    let proc_dir = match std::fs::read_dir("/proc") {
        Ok(d) => d,
        Err(_) => return false,
    };

    for entry in proc_dir.flatten() {
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        if !name_str.chars().all(|c| c.is_ascii_digit()) {
            continue;
        }

        let comm = std::fs::read_to_string(entry.path().join("comm")).unwrap_or_default();
        let cmdline = std::fs::read(entry.path().join("cmdline")).unwrap_or_default();
        if matches_obs_process(&comm, &cmdline) {
            return true;
        }
    }
    false
}

fn publish_obs_state(
    state_tx: &watch::Sender<ObsState>,
    state_watch: &crate::channels::StateWatchers,
    next_state: &ObsState,
) {
    let changed = state_tx.send_if_modified(|current| {
        if current != next_state {
            *current = next_state.clone();
            true
        } else {
            false
        }
    });

    if changed {
        state_watch.publish_obs(next_state.clone());
    }
}

fn fail_all_pending(pending: &mut HashMap<String, PendingRequest>, reason: &str) {
    for (_, req) in pending.drain() {
        if let PendingKind::External(reply) = req.kind {
            let _ = reply.send(Err(reason.to_string()));
        }
    }
}

fn drain_commands_disconnected(cmd_rx: &mut mpsc::Receiver<ObsCommand>) {
    while let Ok(cmd) = cmd_rx.try_recv() {
        let ObsCommand::Request { reply, .. } = cmd;
        let _ = reply.send(Err("OBS WebSocket is not connected".to_string()));
    }
}

fn next_backoff(current: Duration) -> Duration {
    current.saturating_mul(2).min(OBS_BACKOFF_MAX)
}

async fn run_obs_supervisor_loop(
    config: ObsConfig,
    state_watch: crate::channels::StateWatchers,
    state_tx: watch::Sender<ObsState>,
    mut cmd_rx: mpsc::Receiver<ObsCommand>,
) {
    let mut backoff = OBS_BACKOFF_INITIAL;
    let mut last_error_msg: Option<String> = None;

    loop {
        match run_obs_session(&config, &state_watch, &state_tx, &mut cmd_rx).await {
            Ok(()) => {
                // Clean disconnect after an established session
                backoff = OBS_BACKOFF_INITIAL;
                last_error_msg = None;
            }
            Err(SessionError::Auth(msg)) => {
                if last_error_msg.as_deref() != Some(msg.as_str()) {
                    warn!(error = %msg, "OBS WebSocket authentication failed");
                    last_error_msg = Some(msg);
                } else {
                    debug!(error = %last_error_msg.as_deref().unwrap_or(""), "OBS auth retry failed");
                }
            }
            Err(SessionError::Transient { msg, established }) => {
                if established {
                    backoff = OBS_BACKOFF_INITIAL;
                }
                if last_error_msg.as_deref() != Some(msg.as_str()) {
                    warn!(error = %msg, retry_in_secs = backoff.as_secs(), "OBS WebSocket disconnected");
                    last_error_msg = Some(msg);
                } else {
                    debug!(error = %msg, retry_in_secs = backoff.as_secs(), "OBS WebSocket still unreachable");
                }
            }
        }

        drain_commands_disconnected(&mut cmd_rx);

        // Fallback process detection runs off the Tokio worker pool only when WS is down.
        let proc_running = tokio::task::spawn_blocking(is_obs_running)
            .await
            .unwrap_or(false);
        publish_obs_state(
            &state_tx,
            &state_watch,
            &ObsState {
                is_running: proc_running,
                ..Default::default()
            },
        );

        let sleep = tokio::time::sleep(backoff);
        tokio::pin!(sleep);
        loop {
            tokio::select! {
                _ = &mut sleep => break,
                maybe_cmd = cmd_rx.recv() => {
                    match maybe_cmd {
                        Some(ObsCommand::Request { reply, .. }) => {
                            let _ = reply.send(Err("OBS WebSocket is not connected".to_string()));
                        }
                        None => return,
                    }
                }
            }
        }

        backoff = next_backoff(backoff);
    }
}

enum SessionError {
    Auth(String),
    Transient { msg: String, established: bool },
}

type ObsWsStream =
    tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>;

async fn read_next_text_frame(ws: &mut ObsWsStream) -> Result<String, (Option<u16>, String)> {
    loop {
        match ws.next().await {
            Some(Ok(Message::Text(text))) => return Ok(text.to_string()),
            Some(Ok(Message::Ping(_))) | Some(Ok(Message::Pong(_))) => continue,
            Some(Ok(Message::Close(Some(frame)))) => {
                return Err((
                    Some(frame.code.into()),
                    format!("OBS closed connection (code {}): {}", frame.code, frame.reason),
                ));
            }
            Some(Ok(Message::Close(None))) => {
                return Err((None, "OBS closed connection".to_string()));
            }
            Some(Ok(_)) => continue,
            Some(Err(e)) => return Err((None, format!("OBS WebSocket read error: {e}"))),
            None => return Err((None, "OBS WebSocket connection closed".to_string())),
        }
    }
}

async fn send_ws_json(ws: &mut ObsWsStream, value: &serde_json::Value) -> Result<(), String> {
    let payload = value.to_string();
    tokio::time::timeout(OBS_REQUEST_TIMEOUT, ws.send(Message::Text(payload.into())))
        .await
        .map_err(|_| "Timed out sending message to OBS WebSocket".to_string())?
        .map_err(|e| format!("Failed sending message to OBS WebSocket: {e}"))
}

async fn connect_and_identify(config: &ObsConfig) -> Result<ObsWsStream, SessionError> {
    let url = config.websocket_url.trim();
    let (mut ws, _) = tokio::time::timeout(OBS_CONNECT_TIMEOUT, connect_async(url))
        .await
        .map_err(|_| SessionError::Transient {
            msg: format!("Timed out connecting to OBS WebSocket ({url})"),
            established: false,
        })?
        .map_err(|e| SessionError::Transient {
            msg: format!("Could not connect to OBS WebSocket ({url}): {e}"),
            established: false,
        })?;

    // 1. Wait for Hello (op: 0)
    let hello_raw = tokio::time::timeout(OBS_CONNECT_TIMEOUT, read_next_text_frame(&mut ws))
        .await
        .map_err(|_| SessionError::Transient {
            msg: "Timed out waiting for OBS Hello".to_string(),
            established: false,
        })?
        .map_err(|(_, msg)| SessionError::Transient {
            msg,
            established: false,
        })?;

    let hello_val: serde_json::Value =
        serde_json::from_str(&hello_raw).map_err(|e| SessionError::Transient {
            msg: format!("Invalid OBS Hello JSON: {e}"),
            established: false,
        })?;

    if hello_val["op"].as_i64() != Some(0) {
        return Err(SessionError::Transient {
            msg: "Unexpected first opcode from OBS (expected Hello op 0)".to_string(),
            established: false,
        });
    }

    // 2. Build Identify (op: 1) with optional SHA-256 auth and event subscriptions
    let mut identify_data = serde_json::json!({
        "rpcVersion": 1,
        "eventSubscriptions": OBS_EVENT_SUBSCRIPTIONS,
    });

    if let Some(auth_obj) = hello_val["d"].get("authentication").filter(|v| v.is_object()) {
        let challenge = auth_obj["challenge"].as_str().unwrap_or("");
        let salt = auth_obj["salt"].as_str().unwrap_or("");
        if challenge.is_empty() || salt.is_empty() {
            return Err(SessionError::Auth(
                "OBS Hello contained incomplete authentication challenge".to_string(),
            ));
        }
        let password = config
            .websocket_password
            .as_deref()
            .filter(|s| !s.is_empty())
            .ok_or_else(|| {
                SessionError::Auth(
                    "OBS WebSocket requires authentication; set [obs].websocket_password in config.toml"
                        .to_string(),
                )
            })?;
        identify_data["authentication"] =
            serde_json::Value::String(compute_obs_auth(password, salt, challenge));
    }

    let identify = serde_json::json!({
        "op": 1,
        "d": identify_data,
    });
    send_ws_json(&mut ws, &identify)
        .await
        .map_err(|msg| SessionError::Transient {
            msg,
            established: false,
        })?;

    // 3. Wait for Identified (op: 2)
    let identified_raw = tokio::time::timeout(OBS_CONNECT_TIMEOUT, read_next_text_frame(&mut ws))
        .await
        .map_err(|_| SessionError::Transient {
            msg: "Timed out waiting for OBS Identified".to_string(),
            established: false,
        })?
        .map_err(|(code, msg)| {
            if code == Some(4009) {
                SessionError::Auth(
                    "OBS authentication failed (code 4009); check [obs].websocket_password"
                        .to_string(),
                )
            } else {
                SessionError::Transient {
                    msg,
                    established: false,
                }
            }
        })?;

    let identified_val: serde_json::Value =
        serde_json::from_str(&identified_raw).map_err(|e| SessionError::Transient {
            msg: format!("Invalid OBS Identified JSON: {e}"),
            established: false,
        })?;

    if identified_val["op"].as_i64() != Some(2) {
        return Err(SessionError::Auth(format!(
            "OBS rejected Identify (op {:?})",
            identified_val["op"]
        )));
    }

    Ok(ws)
}

async fn send_tracked_request(
    ws: &mut ObsWsStream,
    next_req_id: &mut u64,
    pending: &mut HashMap<String, PendingRequest>,
    req_type: &str,
    req_data: Option<serde_json::Value>,
    kind: PendingKind,
) -> Result<(), String> {
    let req_id = format!("req-{}", *next_req_id);
    *next_req_id += 1;

    let mut d = serde_json::json!({
        "requestType": req_type,
        "requestId": req_id,
    });
    if let Some(data) = req_data {
        d["requestData"] = data;
    }

    let req = serde_json::json!({
        "op": 6,
        "d": d,
    });

    if let Err(e) = send_ws_json(ws, &req).await {
        if let PendingKind::External(reply) = kind {
            let _ = reply.send(Err(e.clone()));
        }
        return Err(e);
    }

    pending.insert(
        req_id,
        PendingRequest {
            sent_at: Instant::now(),
            kind,
        },
    );
    Ok(())
}

fn parse_scene_items(resp: &serde_json::Value) -> Vec<ObsSourceItem> {
    resp["sceneItems"]
        .as_array()
        .map(|items| {
            items
                .iter()
                .filter_map(|item| {
                    let id = item["sceneItemId"].as_i64()?;
                    let name = item["sourceName"].as_str()?.to_string();
                    let enabled = item["sceneItemEnabled"].as_bool().unwrap_or(true);
                    Some(ObsSourceItem { id, name, enabled })
                })
                .collect()
        })
        .unwrap_or_default()
}

fn next_pending_deadline(pending: &HashMap<String, PendingRequest>) -> Option<tokio::time::Instant> {
    pending
        .values()
        .map(|req| tokio::time::Instant::from_std(req.sent_at + OBS_REQUEST_TIMEOUT))
        .min()
}

async fn run_obs_session(
    config: &ObsConfig,
    state_watch: &crate::channels::StateWatchers,
    state_tx: &watch::Sender<ObsState>,
    cmd_rx: &mut mpsc::Receiver<ObsCommand>,
) -> Result<(), SessionError> {
    let mut ws = connect_and_identify(config).await?;
    info!(url = %config.websocket_url, "Connected to OBS WebSocket v5");

    let mut state = ObsState {
        is_running: true,
        ..Default::default()
    };
    let mut next_req_id: u64 = 1;
    let mut pending: HashMap<String, PendingRequest> = HashMap::new();
    let mut snapshot_received = false;

    // Issue initial state queries over the single persistent connection.
    for (req_type, kind) in [
        ("GetSceneList", InternalRefreshKind::SceneList),
        ("GetRecordStatus", InternalRefreshKind::RecordStatus),
        ("GetVirtualCamStatus", InternalRefreshKind::VirtualCamStatus),
    ] {
        if let Err(msg) = send_tracked_request(
            &mut ws,
            &mut next_req_id,
            &mut pending,
            req_type,
            None,
            PendingKind::Internal(kind),
        )
        .await
        {
            fail_all_pending(&mut pending, &msg);
            return Err(SessionError::Transient {
                msg,
                established: false,
            });
        }
    }

    loop {
        let maybe_deadline = next_pending_deadline(&pending);

        tokio::select! {
            ws_item = ws.next() => {
                match ws_item {
                    Some(Ok(Message::Text(text))) => {
                        let Ok(val) = serde_json::from_str::<serde_json::Value>(&text) else {
                            continue;
                        };
                        match val["op"].as_i64() {
                            Some(7) => {
                                let Some(req_id) = val["d"]["requestId"].as_str() else {
                                    continue;
                                };
                                let Some(entry) = pending.remove(req_id) else {
                                    continue;
                                };
                                let ok = val["d"]["requestStatus"]["result"].as_bool() == Some(true);
                                let result = if ok {
                                    Ok(val["d"]["responseData"].clone())
                                } else {
                                    let comment = val["d"]["requestStatus"]["comment"]
                                        .as_str()
                                        .unwrap_or("Request failed");
                                    Err(comment.to_string())
                                };

                                match entry.kind {
                                    PendingKind::External(reply) => {
                                        let _ = reply.send(result);
                                    }
                                    PendingKind::Internal(refresh) => {
                                        let Ok(resp) = result else {
                                            continue;
                                        };
                                        match refresh {
                                            InternalRefreshKind::SceneList => {
                                                snapshot_received = true;
                                                let new_scene = resp["currentProgramSceneName"]
                                                    .as_str()
                                                    .map(|s| s.to_string());
                                                let new_scenes = resp["scenes"]
                                                    .as_array()
                                                    .map(|arr| {
                                                        arr.iter()
                                                            .filter_map(|s| s["sceneName"].as_str().map(|n| n.to_string()))
                                                            .collect()
                                                    })
                                                    .unwrap_or_default();
                                                let scene_changed = new_scene != state.current_scene;
                                                state.current_scene = new_scene.clone();
                                                state.scenes = new_scenes;
                                                if scene_changed {
                                                    state.sources.clear();
                                                }
                                                publish_obs_state(state_tx, state_watch, &state);
                                                if let Some(scene) = new_scene {
                                                    let req_data = serde_json::json!({ "sceneName": scene });
                                                    if let Err(msg) = send_tracked_request(
                                                        &mut ws,
                                                        &mut next_req_id,
                                                        &mut pending,
                                                        "GetSceneItemList",
                                                        Some(req_data),
                                                        PendingKind::Internal(InternalRefreshKind::SceneItems(scene)),
                                                    )
                                                    .await
                                                    {
                                                        fail_all_pending(&mut pending, &msg);
                                                        return Err(SessionError::Transient {
                                                            msg,
                                                            established: snapshot_received,
                                                        });
                                                    }
                                                }
                                            }
                                            InternalRefreshKind::SceneItems(requested_scene) => {
                                                // Guard against stale responses after rapid scene switches.
                                                if state.current_scene.as_deref() == Some(requested_scene.as_str()) {
                                                    state.sources = parse_scene_items(&resp);
                                                    publish_obs_state(state_tx, state_watch, &state);
                                                }
                                            }
                                            InternalRefreshKind::RecordStatus => {
                                                state.is_recording = resp["outputActive"].as_bool().unwrap_or(false);
                                                publish_obs_state(state_tx, state_watch, &state);
                                            }
                                            InternalRefreshKind::VirtualCamStatus => {
                                                state.is_virtual_cam = resp["outputActive"].as_bool().unwrap_or(false);
                                                publish_obs_state(state_tx, state_watch, &state);
                                            }
                                        }
                                    }
                                }
                            }
                            Some(5) => {
                                let event_type = val["d"]["eventType"].as_str().unwrap_or("");
                                let event_data = &val["d"]["eventData"];
                                let mut follow_up_refresh: Option<(&'static str, Option<serde_json::Value>, InternalRefreshKind)> = None;

                                match event_type {
                                    "CurrentProgramSceneChanged" => {
                                        if let Some(scene) = event_data["sceneName"].as_str() {
                                            if state.current_scene.as_deref() != Some(scene) {
                                                state.current_scene = Some(scene.to_string());
                                                state.sources.clear();
                                                publish_obs_state(state_tx, state_watch, &state);
                                            }
                                            follow_up_refresh = Some((
                                                "GetSceneItemList",
                                                Some(serde_json::json!({ "sceneName": scene })),
                                                InternalRefreshKind::SceneItems(scene.to_string()),
                                            ));
                                        }
                                    }
                                    "SceneListChanged" => {
                                        follow_up_refresh = Some((
                                            "GetSceneList",
                                            None,
                                            InternalRefreshKind::SceneList,
                                        ));
                                    }
                                    "RecordStateChanged" => {
                                        if let Some(active) = event_data["outputActive"].as_bool() {
                                            state.is_recording = active;
                                            publish_obs_state(state_tx, state_watch, &state);
                                        }
                                    }
                                    "VirtualcamStateChanged" => {
                                        if let Some(active) = event_data["outputActive"].as_bool() {
                                            state.is_virtual_cam = active;
                                            publish_obs_state(state_tx, state_watch, &state);
                                        }
                                    }
                                    "SceneItemEnableStateChanged" => {
                                        let event_scene = event_data["sceneName"].as_str();
                                        let item_id = event_data["sceneItemId"].as_i64();
                                        let enabled = event_data["sceneItemEnabled"].as_bool();
                                        if event_scene == state.current_scene.as_deref() {
                                            if let (Some(id), Some(is_enabled)) = (item_id, enabled) {
                                                if let Some(item) = state.sources.iter_mut().find(|s| s.id == id) {
                                                    item.enabled = is_enabled;
                                                    publish_obs_state(state_tx, state_watch, &state);
                                                } else if let Some(scene) = state.current_scene.clone() {
                                                    follow_up_refresh = Some((
                                                        "GetSceneItemList",
                                                        Some(serde_json::json!({ "sceneName": scene })),
                                                        InternalRefreshKind::SceneItems(scene),
                                                    ));
                                                }
                                            }
                                        }
                                    }
                                    "SceneItemCreated" | "SceneItemRemoved" | "SceneItemListReindexed" => {
                                        let event_scene = event_data["sceneName"].as_str();
                                        if event_scene == state.current_scene.as_deref() {
                                            if let Some(scene) = state.current_scene.clone() {
                                                follow_up_refresh = Some((
                                                    "GetSceneItemList",
                                                    Some(serde_json::json!({ "sceneName": scene })),
                                                    InternalRefreshKind::SceneItems(scene),
                                                ));
                                            }
                                        }
                                    }
                                    _ => {}
                                }

                                if let Some((req_type, req_data, refresh)) = follow_up_refresh {
                                    if let Err(msg) = send_tracked_request(
                                        &mut ws,
                                        &mut next_req_id,
                                        &mut pending,
                                        req_type,
                                        req_data,
                                        PendingKind::Internal(refresh),
                                    )
                                    .await
                                    {
                                        fail_all_pending(&mut pending, &msg);
                                        return Err(SessionError::Transient {
                                            msg,
                                            established: snapshot_received,
                                        });
                                    }
                                }
                            }
                            _ => {}
                        }
                    }
                    Some(Ok(Message::Ping(_))) | Some(Ok(Message::Pong(_))) => {}
                    Some(Ok(Message::Close(frame))) => {
                        let msg = frame
                            .map(|f| format!("OBS closed connection (code {}): {}", f.code, f.reason))
                            .unwrap_or_else(|| "OBS closed connection".to_string());
                        fail_all_pending(&mut pending, &msg);
                        return Err(SessionError::Transient {
                            msg,
                            established: snapshot_received,
                        });
                    }
                    Some(Ok(_)) => {}
                    Some(Err(e)) => {
                        let msg = format!("OBS WebSocket error: {e}");
                        fail_all_pending(&mut pending, &msg);
                        return Err(SessionError::Transient {
                            msg,
                            established: snapshot_received,
                        });
                    }
                    None => {
                        fail_all_pending(&mut pending, "OBS WebSocket connection closed");
                        return Ok(());
                    }
                }
            }
            maybe_cmd = cmd_rx.recv() => {
                match maybe_cmd {
                    Some(ObsCommand::Request { req_type, req_data, reply }) => {
                        if let Err(msg) = send_tracked_request(
                            &mut ws,
                            &mut next_req_id,
                            &mut pending,
                            &req_type,
                            req_data,
                            PendingKind::External(reply),
                        )
                        .await
                        {
                            fail_all_pending(&mut pending, &msg);
                            return Err(SessionError::Transient {
                                msg,
                                established: snapshot_received,
                            });
                        }
                    }
                    None => {
                        fail_all_pending(&mut pending, "OBS supervisor shutting down");
                        return Ok(());
                    }
                }
            }
            _ = async {
                if let Some(deadline) = maybe_deadline {
                    tokio::time::sleep_until(deadline).await;
                } else {
                    std::future::pending::<()>().await;
                }
            } => {
                let expired_ids: Vec<String> = pending
                    .iter()
                    .filter(|(_, req)| req.sent_at.elapsed() >= OBS_REQUEST_TIMEOUT)
                    .map(|(id, _)| id.clone())
                    .collect();
                if !expired_ids.is_empty() {
                    let msg = format!(
                        "OBS WebSocket request timed out after {}s",
                        OBS_REQUEST_TIMEOUT.as_secs()
                    );
                    for id in expired_ids {
                        if let Some(req) = pending.remove(&id) {
                            if let PendingKind::External(reply) = req.kind {
                                let _ = reply.send(Err(msg.clone()));
                            }
                        }
                    }
                    fail_all_pending(&mut pending, &msg);
                    return Err(SessionError::Transient {
                        msg,
                        established: snapshot_received,
                    });
                }
            }
        }
    }
}

fn parse_niri_obs_window_id(windows_stdout: &str) -> Option<String> {
    let mut current_id: Option<String> = None;

    for line in windows_stdout.lines() {
        if let Some(rest) = line.strip_prefix("Window ID ") {
            let id = rest.split(':').next().unwrap_or("").trim();
            current_id = if id.is_empty() {
                None
            } else {
                Some(id.to_string())
            };
        } else if line.contains("com.obsproject.Studio") || line.contains("Title: \"OBS ") {
            if let Some(id) = current_id.clone() {
                return Some(id);
            }
        }
    }

    None
}

async fn run_niri_command_with_bin(
    bin: &str,
    args: &[&str],
) -> Result<std::process::Output, String> {
    let mut cmd = Command::new(bin);
    cmd.args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());

    let output = tokio::time::timeout(NIRI_CMD_TIMEOUT, cmd.output())
        .await
        .map_err(|_| format!("Timed out waiting for {} {}", bin, args.join(" ")))?
        .map_err(|e| {
            if e.kind() == std::io::ErrorKind::NotFound {
                "Window toggling requires the Niri compositor (niri not available)".to_string()
            } else {
                format!("Failed to call {} {}: {}", bin, args.join(" "), e)
            }
        })?;

    if !output.status.success() {
        let stderr = String::from_utf8_lossy(&output.stderr);
        let detail = stderr.trim();
        return if detail.is_empty() {
            Err("Window toggling requires an active Niri compositor session".to_string())
        } else {
            Err(format!("niri {} failed: {}", args.join(" "), detail))
        };
    }

    Ok(output)
}

async fn spawn_obs_detached() -> Result<String, String> {
    let spawn_result = Command::new("obs")
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn();

    match spawn_result {
        Ok(mut child) => {
            tokio::spawn(async move {
                let _ = child.wait().await;
            });
            Ok("OBS window not open, launched OBS".to_string())
        }
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            let mut child = Command::new("flatpak")
                .args(["run", "com.obsproject.Studio"])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|fe| format!("Could not launch OBS (native or Flatpak): {fe}"))?;
            tokio::spawn(async move {
                let _ = child.wait().await;
            });
            Ok("OBS window not open, launched OBS (Flatpak)".to_string())
        }
        Err(e) => Err(format!("Could not launch OBS: {e}")),
    }
}

/// Toggles OBS window focus in the Niri Wayland compositor without blocking Tokio workers.
pub async fn toggle_obs_window() -> Result<String, String> {
    if std::env::var_os("NIRI_SOCKET").is_none() {
        return Err("Window toggling requires the Niri compositor (NIRI_SOCKET not set)".to_string());
    }

    let focused_output = run_niri_command_with_bin("niri", &["msg", "focused-window"]).await?;
    let focused_str = String::from_utf8_lossy(&focused_output.stdout);
    let is_obs_focused =
        focused_str.contains("com.obsproject.Studio") || focused_str.contains("Title: \"OBS ");

    if is_obs_focused {
        run_niri_command_with_bin("niri", &["msg", "action", "focus-window-previous"]).await?;
        return Ok("Toggled OBS to background".to_string());
    }

    let windows_output = run_niri_command_with_bin("niri", &["msg", "windows"]).await?;
    let windows_str = String::from_utf8_lossy(&windows_output.stdout);

    if let Some(id) = parse_niri_obs_window_id(&windows_str) {
        run_niri_command_with_bin("niri", &["msg", "action", "focus-window", "--id", &id]).await?;
        Ok(format!("Focused OBS window (ID: {})", id))
    } else {
        spawn_obs_detached().await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::net::TcpListener;
    use tokio_tungstenite::accept_async;

    #[test]
    fn test_compute_obs_auth_matches_v5_spec() {
        // Known OBS WebSocket v5 specification vector
        let got = compute_obs_auth("supersecretpassword", "saltvalue", "challengevalue");
        let secret = super::super::discord::encode_base64(&Sha256::digest(
            b"supersecretpasswordsaltvalue",
        ));
        let expected = super::super::discord::encode_base64(&Sha256::digest(
            format!("{secret}challengevalue").as_bytes(),
        ));
        assert_eq!(got, expected);
        assert_eq!(got.len(), 44); // base64-encoded 32-byte SHA-256
    }

    #[test]
    fn test_matches_obs_process_flexible() {
        assert!(matches_obs_process("obs", b"obs\0"));
        assert!(matches_obs_process("obs64", b"/usr/bin/obs64\0"));
        assert!(matches_obs_process("obs-studio", b"/opt/obs-studio\0"));
        assert!(matches_obs_process(
            "bwrap",
            b"bwrap\0--args\0flatpak\0run\0com.obsproject.Studio\0"
        ));
        assert!(matches_obs_process(
            "AppRun",
            b"/home/user/OBS-Studio-30.2.3-x86_64.AppImage\0"
        ));

        // Negative cases (must not false-match)
        assert!(!matches_obs_process("obsidian", b"/usr/bin/obsidian\0"));
        assert!(!matches_obs_process("observer", b"/usr/bin/observer\0"));
        assert!(!matches_obs_process("mconnect", b"/home/user/.local/bin/mconnect\0"));
        assert!(!matches_obs_process("firefox", b"firefox\0https://obsproject.com\0"));
    }

    #[test]
    fn test_parse_niri_obs_window_id() {
        let windows = "\
Window ID 12: (focused)
  Title: \"Alacritty\"
  App ID: \"Alacritty\"

Window ID 42:
  Title: \"OBS 30.2.3 - Profile: Default\"
  App ID: \"com.obsproject.Studio\"
";
        assert_eq!(parse_niri_obs_window_id(windows).as_deref(), Some("42"));

        let no_obs = "\
Window ID 12: (focused)
  Title: \"Firefox\"
  App ID: \"firefox\"
";
        assert_eq!(parse_niri_obs_window_id(no_obs), None);
    }

    #[tokio::test]
    async fn test_toggle_obs_window_non_niri_graceful_error() {
        let err = run_niri_command_with_bin("__mconnect_nonexistent_niri__", &["msg", "windows"])
            .await
            .unwrap_err();
        assert!(err.contains("Niri compositor"), "unexpected error: {err}");
    }

    #[tokio::test]
    async fn test_supervisor_auth_events_and_commands() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let url = format!("ws://{addr}");
        let password = "obs-test-password";
        let salt = "test-salt-123";
        let challenge = "test-challenge-456";
        let expected_auth = compute_obs_auth(password, salt, challenge);

        let server_task = tokio::spawn(async move {
            let (tcp, _) = listener.accept().await.unwrap();
            let mut ws = accept_async(tcp).await.unwrap();

            let hello = serde_json::json!({
                "op": 0,
                "d": {
                    "obsWebSocketVersion": "5.5.0",
                    "rpcVersion": 1,
                    "authentication": { "challenge": challenge, "salt": salt }
                }
            });
            ws.send(Message::Text(hello.to_string().into())).await.unwrap();

            // Expect Identify (op: 1) with matching auth and subscription bitmask
            let identify_msg = match ws.next().await.unwrap().unwrap() {
                Message::Text(t) => serde_json::from_str::<serde_json::Value>(&t).unwrap(),
                other => panic!("expected Identify text frame, got {other:?}"),
            };
            assert_eq!(identify_msg["op"].as_i64(), Some(1));
            assert_eq!(
                identify_msg["d"]["authentication"].as_str(),
                Some(expected_auth.as_str())
            );
            assert_eq!(
                identify_msg["d"]["eventSubscriptions"].as_u64(),
                Some(OBS_EVENT_SUBSCRIPTIONS)
            );

            ws.send(Message::Text(
                serde_json::json!({ "op": 2, "d": { "negotiatedRpcVersion": 1 } })
                    .to_string()
                    .into(),
            ))
            .await
            .unwrap();

            let mut pushed_events = false;
            while let Some(Ok(Message::Text(raw))) = ws.next().await {
                let req: serde_json::Value = serde_json::from_str(&raw).unwrap();
                if req["op"].as_i64() != Some(6) {
                    continue;
                }
                let req_id = req["d"]["requestId"].as_str().unwrap();
                let req_type = req["d"]["requestType"].as_str().unwrap();

                let resp_data = match req_type {
                    "GetSceneList" => serde_json::json!({
                        "currentProgramSceneName": "Main",
                        "scenes": [{ "sceneName": "Main" }, { "sceneName": "BRB" }]
                    }),
                    "GetSceneItemList" => {
                        let scene = req["d"]["requestData"]["sceneName"].as_str().unwrap_or("");
                        if scene == "BRB" {
                            serde_json::json!({
                                "sceneItems": [
                                    { "sceneItemId": 7, "sourceName": "Banner", "sceneItemEnabled": true }
                                ]
                            })
                        } else {
                            serde_json::json!({
                                "sceneItems": [
                                    { "sceneItemId": 1, "sourceName": "Camera", "sceneItemEnabled": true }
                                ]
                            })
                        }
                    }
                    "GetRecordStatus" => serde_json::json!({ "outputActive": false }),
                    "GetVirtualCamStatus" => serde_json::json!({ "outputActive": false }),
                    "SetCurrentProgramScene" => {
                        let scene = req["d"]["requestData"]["sceneName"].as_str().unwrap();
                        assert_eq!(scene, "BRB");
                        serde_json::json!({})
                    }
                    other => panic!("unexpected OBS request: {other}"),
                };

                let resp = serde_json::json!({
                    "op": 7,
                    "d": {
                        "requestType": req_type,
                        "requestId": req_id,
                        "requestStatus": { "result": true, "code": 100 },
                        "responseData": resp_data,
                    }
                });
                ws.send(Message::Text(resp.to_string().into())).await.unwrap();

                if req_type == "GetSceneItemList" && !pushed_events {
                    pushed_events = true;
                    for ev in [
                        serde_json::json!({
                            "op": 5,
                            "d": {
                                "eventType": "RecordStateChanged",
                                "eventData": { "outputActive": true }
                            }
                        }),
                        serde_json::json!({
                            "op": 5,
                            "d": {
                                "eventType": "VirtualcamStateChanged",
                                "eventData": { "outputActive": true }
                            }
                        }),
                        serde_json::json!({
                            "op": 5,
                            "d": {
                                "eventType": "SceneItemEnableStateChanged",
                                "eventData": {
                                    "sceneName": "Main",
                                    "sceneItemId": 1,
                                    "sceneItemEnabled": false
                                }
                            }
                        }),
                    ] {
                        ws.send(Message::Text(ev.to_string().into())).await.unwrap();
                    }
                }
            }
        });

        let cfg = ObsConfig {
            enabled: true,
            websocket_url: url,
            websocket_password: Some(password.to_string()),
        };
        let state_watch = crate::channels::StateWatchers::new();
        let mut watch_rx = state_watch.subscribe();
        let (state_tx, mut state_rx) = watch::channel(ObsState::default());
        let (cmd_tx, cmd_rx) = mpsc::channel(8);

        let sup = tokio::spawn(run_obs_supervisor_loop(cfg, state_watch.clone(), state_tx, cmd_rx));

        // Wait until initial snapshot + events apply
        tokio::time::timeout(Duration::from_secs(3), async {
            loop {
                let s = state_rx.borrow().clone();
                if s.is_running
                    && s.current_scene.as_deref() == Some("Main")
                    && s.is_recording
                    && s.is_virtual_cam
                    && s.sources.first().is_some_and(|i| i.id == 1 && !i.enabled)
                {
                    break;
                }
                state_rx.changed().await.unwrap();
            }
        })
        .await
        .expect("expected OBS state to reflect snapshot + live events");

        // Verify watch event arrived
        let evt = tokio::time::timeout(Duration::from_secs(1), watch_rx.next_event())
            .await
            .expect("expected watch event timeout")
            .expect("expected watch event");
        assert_eq!(evt.payload.as_ref().and_then(|p| p["event_type"].as_str()), Some("obs_state"));

        // External command round-trip through the persistent socket
        let (reply_tx, reply_rx) = oneshot::channel();
        cmd_tx
            .send(ObsCommand::Request {
                req_type: "SetCurrentProgramScene".to_string(),
                req_data: Some(serde_json::json!({ "sceneName": "BRB" })),
                reply: reply_tx,
            })
            .await
            .unwrap();
        let res = tokio::time::timeout(Duration::from_secs(2), reply_rx)
            .await
            .unwrap()
            .unwrap();
        assert!(res.is_ok());

        sup.abort();
        server_task.abort();
    }

    #[tokio::test]
    async fn test_supervisor_times_out_on_hung_server() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let url = format!("ws://{addr}");

        // Accept TCP and stall forever without completing WS upgrade
        let server_task = tokio::spawn(async move {
            let mut held = Vec::new();
            while let Ok((stream, _)) = listener.accept().await {
                held.push(stream);
            }
        });

        let cfg = ObsConfig {
            enabled: true,
            websocket_url: url,
            websocket_password: None,
        };
        let start = Instant::now();
        let err = connect_and_identify(&cfg).await.expect_err("must time out");
        assert!(start.elapsed() < Duration::from_secs(4));
        assert!(matches!(err, SessionError::Transient { .. }));

        server_task.abort();
    }

    #[tokio::test]
    async fn test_supervisor_missing_password_error() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let url = format!("ws://{addr}");

        let server_task = tokio::spawn(async move {
            let (tcp, _) = listener.accept().await.unwrap();
            let mut ws = accept_async(tcp).await.unwrap();
            let hello = serde_json::json!({
                "op": 0,
                "d": {
                    "obsWebSocketVersion": "5.5.0",
                    "rpcVersion": 1,
                    "authentication": { "challenge": "abc", "salt": "xyz" }
                }
            });
            ws.send(Message::Text(hello.to_string().into())).await.unwrap();
            tokio::time::sleep(Duration::from_secs(2)).await;
        });

        let cfg = ObsConfig {
            enabled: true,
            websocket_url: url,
            websocket_password: None,
        };
        let err = connect_and_identify(&cfg).await.expect_err("must reject missing password");
        match err {
            SessionError::Auth(msg) => assert!(msg.contains("websocket_password")),
            SessionError::Transient { msg, .. } => panic!("expected Auth error, got Transient: {msg}"),
        }

        server_task.abort();
    }
}

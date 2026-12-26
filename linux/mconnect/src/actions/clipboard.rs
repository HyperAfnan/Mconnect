use crate::actions::clipboard_image::{
    clear_temp_dir, clipboard_image_temp_dir, compress_image_to_limit, compute_sha256_hex,
    decode_image_chunk, encode_image_chunk, format_image_snippet, is_allowed_image_mime,
    read_uds_frame, select_first_supported_mime, validate_image_magic, write_uds_frame,
    InboundImageTransfer, SelectedMime, DEFAULT_MAX_IMAGE_BYTES, DEFAULT_MAX_RAW_IMAGE_BYTES,
    HARD_MAX_IMAGE_BYTES, IMAGE_CHUNK_BYTES, TRANSFER_INACTIVITY_TIMEOUT, UDS_KIND_IMAGE,
    UDS_KIND_TEXT,
};
use crate::config::ClipboardConfig;
use crate::protocol::WireMessage;
use serde_json::json;
use std::collections::hash_map::DefaultHasher;
use std::collections::HashMap;
use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{UnixListener, UnixStream};
use tokio::process::Command;
use tokio::sync::{broadcast, mpsc, Mutex};
use tracing::{debug, error, info, warn};
use uuid::Uuid;

const OUTBOUND_IMAGE_QUEUE_CHUNKS: usize = 8; // 8 * 32 KiB = 256 KiB ceiling per client
const IMAGE_SETTER_TIMEOUT: Duration = Duration::from_secs(5);

#[derive(Debug)]
struct ClipboardState {
    last_set_hash: u64,
    suppress_until: Instant,
    last_desktop_hash: u64,
    last_desktop_text: String,
    last_set_image_sha: Option<String>,
    image_suppress_until: Instant,
    last_desktop_image_sha: Option<String>,
    event_tx: Option<broadcast::Sender<WireMessage>>,
    outbound_clients: HashMap<String, mpsc::Sender<Vec<u8>>>,
}

impl Default for ClipboardState {
    fn default() -> Self {
        Self {
            last_set_hash: 0,
            suppress_until: Instant::now(),
            last_desktop_hash: 0,
            last_desktop_text: String::new(),
            last_set_image_sha: None,
            image_suppress_until: Instant::now(),
            last_desktop_image_sha: None,
            event_tx: None,
            outbound_clients: HashMap::new(),
        }
    }
}

/// Owns clipboard echo-suppression, last-text state, and per-session image transfers (no globals).
pub struct ClipboardService {
    state: Mutex<ClipboardState>,
    inbound_transfers: Mutex<HashMap<String, InboundImageTransfer>>,
}

impl Default for ClipboardService {
    fn default() -> Self {
        Self::new()
    }
}

impl std::fmt::Debug for ClipboardService {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ClipboardService").finish()
    }
}

impl ClipboardService {
    pub fn new() -> Self {
        Self {
            state: Mutex::new(ClipboardState::default()),
            inbound_transfers: Mutex::new(HashMap::new()),
        }
    }

    pub async fn set_event_broadcaster(&self, tx: broadcast::Sender<WireMessage>) {
        let mut state = self.state.lock().await;
        state.event_tx = Some(tx);
    }

    pub async fn register_outbound_client(&self, session_id: &str) -> mpsc::Receiver<Vec<u8>> {
        let (tx, rx) = mpsc::channel(OUTBOUND_IMAGE_QUEUE_CHUNKS);
        let mut state = self.state.lock().await;
        state.outbound_clients.insert(session_id.to_string(), tx);
        rx
    }

    pub async fn unregister_outbound_client(&self, session_id: &str) {
        {
            let mut state = self.state.lock().await;
            state.outbound_clients.remove(session_id);
        }
        // Dropping InboundImageTransfer immediately removes any partial `.part` temp file.
        let mut transfers = self.inbound_transfers.lock().await;
        transfers.remove(session_id);
    }

    pub async fn reconcile_last_client_disconnect(&self) {
        let mut transfers = self.inbound_transfers.lock().await;
        transfers.clear();
        drop(transfers);
        clear_temp_dir(&clipboard_image_temp_dir());
    }

    /// Sets the desktop clipboard text contents using Wayland (`wl-copy`) or X11 (`xclip`).
    /// Enforces `max_size_bytes` on the UTF-8 payload before updating state or spawning utilities.
    /// Records hash and a 2000ms suppression window to prevent echo ping-pong.
    pub async fn set_clipboard_with_limit(
        &self,
        params: &serde_json::Value,
        max_size_bytes: usize,
        runtime: &crate::runtime_state::RuntimeState,
    ) -> Result<String, String> {
        let text = params
            .get("text")
            .and_then(|v| v.as_str())
            .or_else(|| {
                params
                    .get("params")
                    .and_then(|p| p.get("text"))
                    .and_then(|v| v.as_str())
            })
            .ok_or_else(|| "Missing 'text' parameter in clipboard_set".to_string())?;

        if text.len() > max_size_bytes {
            return Err(format!(
                "Clipboard payload exceeds maximum size ({} > {} bytes)",
                text.len(),
                max_size_bytes
            ));
        }

        let text_hash = compute_hash(text);

        {
            let mut state = self.state.lock().await;
            state.last_set_hash = text_hash;
            state.suppress_until = Instant::now() + Duration::from_millis(2000);
            state.last_desktop_hash = text_hash;
            state.last_desktop_text = text.to_string();
        }
        runtime.set_clipboard_snippet(text.to_string());

        if is_command_available("wl-copy").await {
            run_clipboard_setter("wl-copy", &[], text, CLIPBOARD_UTIL_TIMEOUT).await?;
            info!(chars = text.len(), "Updated desktop clipboard via wl-copy");
            return Ok(format!("Clipboard set ({} chars)", text.len()));
        }

        if is_command_available("xclip").await {
            run_clipboard_setter(
                "xclip",
                &["-selection", "clipboard"],
                text,
                CLIPBOARD_UTIL_TIMEOUT,
            )
            .await?;
            info!(chars = text.len(), "Updated desktop clipboard via xclip");
            return Ok(format!("Clipboard set ({} chars)", text.len()));
        }

        Err("Neither wl-copy nor xclip is available on host system".to_string())
    }

    /// Registers an inbound chunked clipboard image transfer for `session_id`.
    /// Replaces (and deletes temp file for) any prior unfinished transfer on the same session.
    pub async fn handle_image_offer(
        &self,
        session_id: &str,
        params: &serde_json::Value,
        max_image_bytes: usize,
    ) -> Result<String, String> {
        let transfer_id_str = params
            .get("transfer_id")
            .and_then(|v| v.as_str())
            .ok_or_else(|| "Missing 'transfer_id' in clipboard_image_offer".to_string())?;
        let transfer_id = Uuid::parse_str(transfer_id_str)
            .map_err(|_| "Invalid UUID 'transfer_id' in clipboard_image_offer".to_string())?;
        let mime = params
            .get("mime")
            .and_then(|v| v.as_str())
            .ok_or_else(|| "Missing 'mime' in clipboard_image_offer".to_string())?;
        let size_bytes = params
            .get("size_bytes")
            .and_then(|v| v.as_u64())
            .ok_or_else(|| "Missing 'size_bytes' in clipboard_image_offer".to_string())?
            as usize;
        let sha256 = params
            .get("sha256")
            .and_then(|v| v.as_str())
            .ok_or_else(|| "Missing 'sha256' in clipboard_image_offer".to_string())?;
        let chunk_size = params
            .get("chunk_size")
            .and_then(|v| v.as_u64())
            .unwrap_or(IMAGE_CHUNK_BYTES as u64) as usize;
        let total_chunks = params
            .get("total_chunks")
            .and_then(|v| v.as_u64())
            .ok_or_else(|| "Missing 'total_chunks' in clipboard_image_offer".to_string())?
            as u32;
        let timestamp = params
            .get("timestamp")
            .and_then(|v| v.as_u64())
            .unwrap_or_else(now_unix_ms);

        let effective_limit = max_image_bytes.min(HARD_MAX_IMAGE_BYTES);
        let temp_dir = clipboard_image_temp_dir();
        let transfer = InboundImageTransfer::begin(
            &temp_dir,
            transfer_id,
            mime,
            size_bytes,
            sha256,
            chunk_size,
            total_chunks,
            timestamp,
            effective_limit,
        )?;

        let mut transfers = self.inbound_transfers.lock().await;
        // Dropping any replaced transfer cleans up its `.part` file immediately.
        transfers.insert(session_id.to_string(), transfer);
        info!(
            transfer_id = %transfer_id,
            mime,
            size_bytes,
            total_chunks,
            "Accepted inbound clipboard image offer"
        );
        Ok(format!("Image offer accepted ({transfer_id})"))
    }

    pub async fn handle_image_abort(&self, session_id: &str, params: &serde_json::Value) -> String {
        let target_id = params
            .get("transfer_id")
            .and_then(|v| v.as_str())
            .and_then(|s| Uuid::parse_str(s).ok());
        let mut transfers = self.inbound_transfers.lock().await;
        let should_remove = match (transfers.get(session_id), target_id) {
            (Some(active), Some(id)) => active.transfer_id == id,
            (Some(_), None) => true,
            (None, _) => false,
        };
        if should_remove {
            transfers.remove(session_id);
        }
        "Image transfer aborted".to_string()
    }

    /// Processes an incoming `0x04` binary chunk. Returns an optional ack/abort event to send
    /// back to the initiating session when the transfer finishes or fails.
    pub async fn handle_image_chunk(
        &self,
        session_id: &str,
        frame: &[u8],
        runtime: &crate::runtime_state::RuntimeState,
    ) -> Option<WireMessage> {
        let Some((transfer_id, seq, payload)) = decode_image_chunk(frame) else {
            warn!("Rejected malformed 0x04 clipboard image chunk");
            return None;
        };

        let completed_or_err = {
            let mut transfers = self.inbound_transfers.lock().await;
            let Some(active) = transfers.get_mut(session_id) else {
                debug!(transfer_id = %transfer_id, "Ignoring chunk for unknown/inactive transfer");
                return None;
            };
            if active.transfer_id != transfer_id {
                debug!(transfer_id = %transfer_id, "Ignoring chunk for superseded transfer");
                return None;
            }
            if active.is_expired(Instant::now(), TRANSFER_INACTIVITY_TIMEOUT) {
                transfers.remove(session_id);
                return Some(WireMessage::event(
                    "clipboard_image_abort",
                    json!({
                        "transfer_id": transfer_id.to_string(),
                        "reason": "Transfer timed out",
                    }),
                ));
            }
            if let Err(err) = active.append_chunk(seq, payload) {
                warn!(transfer_id = %transfer_id, error = %err, "Aborting inbound clipboard image transfer");
                transfers.remove(session_id);
                return Some(WireMessage::event(
                    "clipboard_image_abort",
                    json!({
                        "transfer_id": transfer_id.to_string(),
                        "reason": err,
                    }),
                ));
            }
            if active.is_complete() {
                transfers.remove(session_id).map(|tx| tx.finalize())
            } else {
                None
            }
        };

        let Some(final_res) = completed_or_err else {
            return None;
        };

        let completed = match final_res {
            Ok(c) => c,
            Err(err) => {
                warn!(transfer_id = %transfer_id, error = %err, "Inbound clipboard image finalization failed");
                return Some(WireMessage::event(
                    "clipboard_image_ack",
                    json!({
                        "transfer_id": transfer_id.to_string(),
                        "success": false,
                        "reason": err,
                    }),
                ));
            }
        };

        {
            let mut state = self.state.lock().await;
            state.last_set_image_sha = Some(completed.sha256.clone());
            state.image_suppress_until = Instant::now() + Duration::from_millis(2000);
            state.last_desktop_image_sha = Some(completed.sha256.clone());
        }

        let snippet = format_image_snippet(&completed.mime, completed.size_bytes as u64);
        match set_clipboard_image_from_file(&completed.path, &completed.mime).await {
            Ok(()) => {
                runtime.set_clipboard_snippet(snippet);
                info!(
                    transfer_id = %completed.transfer_id,
                    mime = %completed.mime,
                    bytes = completed.size_bytes,
                    "Applied incoming clipboard image to desktop"
                );
                Some(WireMessage::event(
                    "clipboard_image_ack",
                    json!({
                        "transfer_id": completed.transfer_id.to_string(),
                        "success": true,
                        "reason": null,
                    }),
                ))
            }
            Err(err) => {
                warn!(transfer_id = %completed.transfer_id, error = %err, "Failed applying clipboard image");
                Some(WireMessage::event(
                    "clipboard_image_ack",
                    json!({
                        "transfer_id": completed.transfer_id.to_string(),
                        "success": false,
                        "reason": err,
                    }),
                ))
            }
        }
    }

    pub async fn get_clipboard_data_for_session(
        &self,
        session_id: &str,
        cfg: &ClipboardConfig,
    ) -> Result<(serde_json::Value, Option<(Uuid, Arc<Vec<u8>>)>), String> {
        if is_command_available("wl-paste").await {
            let types = read_wayland_mime_types().await.unwrap_or_default();
            match select_first_supported_mime(&types, cfg.sync_images) {
                SelectedMime::Sensitive => {
                    return Err(
                        "Clipboard contains sensitive data (e.g. password manager)".to_string(),
                    );
                }
                SelectedMime::Image(mime) if cfg.sync_images => {
                    let raw = read_wayland_image_bytes(&mime, cfg.max_raw_image_size_bytes).await?;
                    let max_img = cfg.max_image_size_bytes.min(HARD_MAX_IMAGE_BYTES);
                    let (bytes, out_mime, compressed) = tokio::task::spawn_blocking(move || {
                        compress_image_to_limit(raw, &mime, max_img)
                    })
                    .await
                    .map_err(|e| format!("Image compression task failed: {e}"))??;
                    if compressed {
                        info!(mime = %out_mime, bytes = bytes.len(), "Compressed desktop image for clipboard_get");
                    }
                    let sha256 = compute_sha256_hex(&bytes);
                    let transfer_id = Uuid::new_v4();
                    let size_bytes = bytes.len();
                    let total_chunks = size_bytes.div_ceil(IMAGE_CHUNK_BYTES) as u32;
                    let timestamp = now_unix_ms();

                    let meta = json!({
                        "kind": "image",
                        "mime": out_mime,
                        "size_bytes": size_bytes,
                        "sha256": sha256,
                        "chunk_size": IMAGE_CHUNK_BYTES,
                        "total_chunks": total_chunks,
                        "timestamp": timestamp,
                        "transfer_id": transfer_id.to_string(),
                    });
                    let stream_payload = if session_id.is_empty() {
                        None
                    } else {
                        Some((transfer_id, Arc::new(bytes)))
                    };
                    return Ok((meta, stream_payload));
                }
                _ => {
                    let output = tokio::time::timeout(
                        Duration::from_millis(800),
                        Command::new("wl-paste").arg("-n").output(),
                    )
                    .await
                    .map_err(|_| "Timeout reading clipboard from wl-paste".to_string())?
                    .map_err(|e| format!("Failed to execute wl-paste: {e}"))?;

                    if output.status.success() {
                        let text = String::from_utf8_lossy(&output.stdout).to_string();
                        return Ok((json!({ "text": text, "timestamp": now_unix_ms() }), None));
                    }
                }
            }
        }
        if is_command_available("xclip").await {
            let output = tokio::time::timeout(
                Duration::from_millis(800),
                Command::new("xclip")
                    .args(["-selection", "clipboard", "-o"])
                    .output(),
            )
            .await
            .map_err(|_| "Timeout reading clipboard from xclip".to_string())?
            .map_err(|e| format!("Failed to execute xclip: {e}"))?;

            if output.status.success() {
                let text = String::from_utf8_lossy(&output.stdout).to_string();
                return Ok((json!({ "text": text, "timestamp": now_unix_ms() }), None));
            }
        }

        let state = self.state.lock().await;
        Ok((
            json!({ "text": state.last_desktop_text, "timestamp": now_unix_ms() }),
            None,
        ))
    }

    pub async fn start_session_image_stream(
        &self,
        session_id: &str,
        transfer_id: Uuid,
        bytes: Arc<Vec<u8>>,
    ) {
        let sender = {
            let state = self.state.lock().await;
            state.outbound_clients.get(session_id).cloned()
        };
        if let Some(tx) = sender {
            tokio::spawn(async move {
                spawn_chunk_stream(tx, transfer_id, bytes).await;
            });
        }
    }

    #[allow(dead_code)]
    pub async fn get_clipboard_data(&self) -> Result<serde_json::Value, String> {
        let cfg = ClipboardConfig::default();
        self.get_clipboard_data_for_session("", &cfg)
            .await
            .map(|(v, _)| v)
    }

    pub async fn get_clipboard(&self) -> Result<String, String> {
        self.get_clipboard_data().await.map(|v| v.to_string())
    }

    async fn broadcast_image_to_clients(&self, offer: WireMessage, bytes: Arc<Vec<u8>>, transfer_id: Uuid) {
        let (event_tx, senders): (_, Vec<mpsc::Sender<Vec<u8>>>) = {
            let state = self.state.lock().await;
            (
                state.event_tx.clone(),
                state.outbound_clients.values().cloned().collect(),
            )
        };
        if senders.is_empty() {
            return;
        }
        if let Some(tx) = event_tx {
            let _ = tx.send(offer);
        }
        for sender in senders {
            let data = Arc::clone(&bytes);
            tokio::spawn(async move {
                spawn_chunk_stream(sender, transfer_id, data).await;
            });
        }
    }

    /// Supervises `wl-paste --watch` and receives framed text/image clipboard changes over UDS.
    pub async fn run_supervisor(
        self: Arc<Self>,
        event_tx: broadcast::Sender<WireMessage>,
        runtime: crate::runtime_state::RuntimeState,
        max_size_bytes: usize,
        sync_images: bool,
        max_image_size_bytes: usize,
        max_raw_image_size_bytes: usize,
    ) {
        self.set_event_broadcaster(event_tx.clone()).await;
        clear_temp_dir(&clipboard_image_temp_dir());

        let sock_path = get_socket_path();
        if sock_path.exists() {
            #[cfg(unix)]
            {
                if let Ok(meta) = std::fs::symlink_metadata(&sock_path) {
                    if meta.file_type().is_symlink() {
                        warn!(path = %sock_path.display(), "Refusing to remove symlink at clipboard socket path");
                        return;
                    }
                }
            }
            let _ = std::fs::remove_file(&sock_path);
        }

        let listener = match UnixListener::bind(&sock_path) {
            Ok(l) => {
                #[cfg(unix)]
                {
                    use std::os::unix::fs::PermissionsExt;
                    let _ = std::fs::set_permissions(&sock_path, std::fs::Permissions::from_mode(0o600));
                }
                l
            }
            Err(e) => {
                warn!(error = %e, path = %sock_path.display(), "Failed to bind clipboard Unix domain socket");
                return;
            }
        };

        info!(socket = %sock_path.display(), "Clipboard supervisor listening on Unix domain socket");

        let effective_max_image = max_image_size_bytes.min(HARD_MAX_IMAGE_BYTES);
        #[allow(unused_variables)]
        let watcher_child = if is_command_available("wl-paste").await {
            let current_exe = std::env::current_exe().unwrap_or_else(|_| PathBuf::from("mconnect"));
            let current_exe_str = current_exe.to_string_lossy().to_string();
            let max_bytes_str = max_size_bytes.to_string();
            let max_img_str = effective_max_image.to_string();
            let max_raw_str = max_raw_image_size_bytes.to_string();
            let mut args = vec![
                "--watch".to_string(),
                current_exe_str.clone(),
                "clip-hook".to_string(),
                "--max-bytes".to_string(),
                max_bytes_str,
                "--max-image-bytes".to_string(),
                max_img_str,
                "--max-raw-image-bytes".to_string(),
                max_raw_str,
            ];
            if !sync_images {
                args.push("--no-images".to_string());
            }
            match Command::new("wl-paste")
                .args(&args)
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .kill_on_drop(true)
                .spawn()
            {
                Ok(child) => {
                    info!(exe = %current_exe_str, sync_images, "Supervising wl-paste clipboard watcher");
                    Some(child)
                }
                Err(e) => {
                    warn!(error = %e, "Could not spawn wl-paste --watch watcher");
                    None
                }
            }
        } else {
            debug!("wl-paste not found on host; passive clipboard mode active");
            None
        };

        loop {
            match listener.accept().await {
                Ok((mut socket, _)) => {
                    let tx = event_tx.clone();
                    let svc = Arc::clone(&self);
                    let rt = runtime.clone();
                    tokio::spawn(async move {
                        if tx.receiver_count() == 0 {
                            debug!("Ignoring desktop clipboard hook event with 0 connected clients");
                            return;
                        }
                        let framed = match read_uds_frame(
                            &mut socket,
                            max_size_bytes,
                            effective_max_image,
                        )
                        .await
                        {
                            Ok(Some(f)) => f,
                            Ok(None) => return,
                            Err(e) => {
                                warn!(error = %e, "Error reading from clipboard hook socket");
                                return;
                            }
                        };
                        if tx.receiver_count() == 0 {
                            return;
                        }
                        let (kind, mime, payload) = framed;
                        match kind {
                            UDS_KIND_TEXT => {
                                let Ok(text) = String::from_utf8(payload) else {
                                    return;
                                };
                                let hash = compute_hash(&text);
                                let now = Instant::now();
                                {
                                    let mut state = svc.state.lock().await;
                                    if (state.last_set_hash == hash && now < state.suppress_until)
                                        || state.last_desktop_hash == hash
                                    {
                                        debug!(hash = hash, "Suppressing clipboard echo reflection");
                                        return;
                                    }
                                    state.last_desktop_hash = hash;
                                    state.last_desktop_text = text.clone();
                                }
                                rt.set_clipboard_snippet(text.clone());
                                info!(chars = text.len(), "Broadcasting desktop clipboard change to clients");
                                let msg = WireMessage::event(
                                    "clipboard_update",
                                    json!({
                                        "text": text,
                                        "timestamp": now_unix_ms(),
                                    }),
                                );
                                let _ = tx.send(msg);
                            }
                            UDS_KIND_IMAGE if sync_images => {
                                if !is_allowed_image_mime(&mime) || !validate_image_magic(&mime, &payload) {
                                    warn!(mime = %mime, "Rejected invalid clipboard image from hook");
                                    return;
                                }
                                let sha256 = compute_sha256_hex(&payload);
                                let now = Instant::now();
                                {
                                    let mut state = svc.state.lock().await;
                                    if (state.last_set_image_sha.as_deref() == Some(sha256.as_str())
                                        && now < state.image_suppress_until)
                                        || state.last_desktop_image_sha.as_deref() == Some(sha256.as_str())
                                    {
                                        debug!("Suppressing clipboard image echo reflection");
                                        return;
                                    }
                                    state.last_desktop_image_sha = Some(sha256.clone());
                                }
                                let size_bytes = payload.len();
                                let transfer_id = Uuid::new_v4();
                                let total_chunks = size_bytes.div_ceil(IMAGE_CHUNK_BYTES) as u32;
                                let timestamp = now_unix_ms();
                                rt.set_clipboard_snippet(format_image_snippet(&mime, size_bytes as u64));
                                info!(
                                    transfer_id = %transfer_id,
                                    mime = %mime,
                                    bytes = size_bytes,
                                    total_chunks,
                                    "Broadcasting desktop clipboard image to clients"
                                );
                                let offer = WireMessage::event(
                                    "clipboard_image_offer",
                                    json!({
                                        "transfer_id": transfer_id.to_string(),
                                        "mime": mime,
                                        "size_bytes": size_bytes,
                                        "sha256": sha256,
                                        "chunk_size": IMAGE_CHUNK_BYTES,
                                        "total_chunks": total_chunks,
                                        "timestamp": timestamp,
                                        "source": "desktop",
                                    }),
                                );
                                svc.broadcast_image_to_clients(offer, Arc::new(payload), transfer_id)
                                    .await;
                            }
                            _ => {}
                        }
                    });
                }
                Err(e) => {
                    error!(error = %e, "Error accepting connection on clipboard socket");
                    tokio::time::sleep(Duration::from_millis(200)).await;
                }
            }
        }
    }
}

async fn spawn_chunk_stream(
    sender: mpsc::Sender<Vec<u8>>,
    transfer_id: Uuid,
    bytes: Arc<Vec<u8>>,
) {
    for (seq, chunk) in bytes.chunks(IMAGE_CHUNK_BYTES).enumerate() {
        let frame = encode_image_chunk(transfer_id, seq as u32, chunk);
        if sender.send(frame).await.is_err() {
            debug!(transfer_id = %transfer_id, seq, "Outbound image stream stopped (client disconnected)");
            break;
        }
    }
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

pub fn compute_hash(s: &str) -> u64 {
    let mut hasher = DefaultHasher::new();
    s.hash(&mut hasher);
    hasher.finish()
}

pub fn get_socket_path() -> PathBuf {
    crate::runtime_state::resolve_secure_runtime_dir().join("mconnect-clipboard.sock")
}

pub const DEFAULT_MAX_CLIPBOARD_BYTES: usize = 1_048_576; // 1 MiB
const CLIPBOARD_UTIL_TIMEOUT: Duration = Duration::from_secs(2);

async fn run_clipboard_setter(
    cmd: &str,
    args: &[&str],
    text: &str,
    timeout: Duration,
) -> Result<(), String> {
    let mut child = Command::new(cmd)
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn {cmd}: {e}"))?;

    let mut stdin = child.stdin.take();
    let write_and_wait = async {
        if let Some(mut pipe) = stdin.take() {
            pipe.write_all(text.as_bytes()).await?;
            pipe.flush().await?;
            drop(pipe);
        }
        child.wait().await
    };

    match tokio::time::timeout(timeout, write_and_wait).await {
        Ok(Ok(status)) => {
            if status.success() {
                Ok(())
            } else {
                Err(format!("{cmd} exited with status {status}"))
            }
        }
        Ok(Err(e)) => Err(format!("Failed writing to {cmd}: {e}")),
        Err(_) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
            Err(format!("Timed out updating clipboard via {cmd}"))
        }
    }
}

async fn set_clipboard_image_from_file(path: &Path, mime: &str) -> Result<(), String> {
    let file = std::fs::File::open(path)
        .map_err(|e| format!("Failed to open verified clipboard image file: {e}"))?;
    if is_command_available("wl-copy").await {
        return run_clipboard_file_setter("wl-copy", &["--type", mime], file, IMAGE_SETTER_TIMEOUT)
            .await;
    }
    if is_command_available("xclip").await {
        return run_clipboard_file_setter(
            "xclip",
            &["-selection", "clipboard", "-t", mime, "-i"],
            file,
            IMAGE_SETTER_TIMEOUT,
        )
        .await;
    }
    Err("Neither wl-copy nor xclip is available on host system".to_string())
}

async fn run_clipboard_file_setter(
    cmd: &str,
    args: &[&str],
    file: std::fs::File,
    timeout: Duration,
) -> Result<(), String> {
    let mut child = Command::new(cmd)
        .args(args)
        .stdin(Stdio::from(file))
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn {cmd}: {e}"))?;

    match tokio::time::timeout(timeout, child.wait()).await {
        Ok(Ok(status)) if status.success() => Ok(()),
        Ok(Ok(status)) => Err(format!("{cmd} exited with status {status}")),
        Ok(Err(e)) => Err(format!("Failed waiting on {cmd}: {e}")),
        Err(_) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
            Err(format!("Timed out updating clipboard image via {cmd}"))
        }
    }
}

/// Helper to determine if a set of MIME types contains password manager hints.
#[allow(dead_code)]
pub fn is_sensitive_mime_types(types: &str) -> bool {
    select_first_supported_mime(types, true) == SelectedMime::Sensitive
}

async fn read_wayland_mime_types() -> Option<String> {
    let result = tokio::time::timeout(
        CLIPBOARD_UTIL_TIMEOUT,
        Command::new("wl-paste").arg("--list-types").output(),
    )
    .await;
    if let Ok(Ok(output)) = result {
        if output.status.success() {
            return Some(String::from_utf8_lossy(&output.stdout).to_string());
        }
    }
    None
}

async fn read_wayland_image_bytes(mime: &str, max_raw_bytes: usize) -> Result<Vec<u8>, String> {
    let mut child = Command::new("wl-paste")
        .args(["--type", mime])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn wl-paste --type {mime}: {e}"))?;

    let mut stdout = child
        .stdout
        .take()
        .ok_or_else(|| "Failed to capture wl-paste stdout".to_string())?;

    let read_res = tokio::time::timeout(
        IMAGE_SETTER_TIMEOUT,
        read_bounded_bytes(&mut stdout, max_raw_bytes),
    )
    .await;
    match read_res {
        Ok(Ok(Some(bytes))) => {
            let _ = child.wait().await;
            Ok(bytes)
        }
        Ok(Ok(None)) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
            Err(format!(
                "Clipboard image is empty or exceeds raw limit ({max_raw_bytes} bytes)"
            ))
        }
        Ok(Err(e)) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
            Err(format!("Failed reading image from wl-paste: {e}"))
        }
        Err(_) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
            Err("Timed out reading image from wl-paste".to_string())
        }
    }
}

async fn read_bounded_bytes<R: AsyncReadExt + Unpin>(
    reader: &mut R,
    max_size_bytes: usize,
) -> std::io::Result<Option<Vec<u8>>> {
    let mut buffer = Vec::new();
    let mut take = reader.take(max_size_bytes.saturating_add(1) as u64);
    take.read_to_end(&mut buffer).await?;
    if buffer.is_empty() || buffer.len() > max_size_bytes {
        return Ok(None);
    }
    Ok(Some(buffer))
}

async fn read_wayland_text_bytes(mime: &str, max_text_bytes: usize) -> Result<Vec<u8>, String> {
    let mut child = Command::new("wl-paste")
        .args(["--type", mime, "-n"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn wl-paste --type {mime} -n: {e}"))?;

    let mut stdout = child
        .stdout
        .take()
        .ok_or_else(|| "Failed to capture wl-paste stdout".to_string())?;

    let read_res = tokio::time::timeout(
        CLIPBOARD_UTIL_TIMEOUT,
        read_bounded_bytes(&mut stdout, max_text_bytes),
    )
    .await;
    match read_res {
        Ok(Ok(Some(bytes))) => {
            let _ = child.wait().await;
            Ok(bytes)
        }
        Ok(Ok(None)) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
            Err("Clipboard text is empty or exceeds max size".to_string())
        }
        Ok(Err(e)) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
            Err(format!("Failed reading text from wl-paste: {e}"))
        }
        Err(_) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
            Err("Timed out reading text from wl-paste".to_string())
        }
    }
}

/// Releases `wl-paste --watch`'s stdin pipe immediately (redirecting fd 0 to `/dev/null`)
/// so `wl-paste --watch` returns to its event loop and never deadlocks against a child
/// `wl-paste --type <mime>` call on payloads larger than the 64 KiB pipe buffer.
#[cfg(unix)]
fn release_watcher_stdin() {
    use std::os::unix::io::AsRawFd;
    if let Ok(devnull) = std::fs::File::open("/dev/null") {
        unsafe {
            libc::dup2(devnull.as_raw_fd(), 0);
        }
    }
}

#[cfg(not(unix))]
fn release_watcher_stdin() {}

/// Client hook: executed by `wl-paste --watch mconnect clip-hook ...`.
/// Uses FIFO MIME selection (after full sensitive-MIME check), compresses images > `max_image_bytes`
/// inside this short-lived process, and writes a framed message to `mconnect-clipboard.sock`.
pub async fn send_clip_hook_with_limits(
    max_text_bytes: usize,
    max_image_bytes: usize,
    max_raw_image_bytes: usize,
    sync_images: bool,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    release_watcher_stdin();

    let sock_path = get_socket_path();
    if !sock_path.exists() {
        return Ok(());
    }

    if let Ok(state_var) = std::env::var("CLIPBOARD_STATE") {
        match state_var.as_str() {
            "sensitive" | "nil" | "clear" => return Ok(()),
            _ => {}
        }
    }

    let types_opt = read_wayland_mime_types().await;
    let selected = types_opt
        .as_deref()
        .map(|t| select_first_supported_mime(t, sync_images))
        .unwrap_or(SelectedMime::None);

    match selected {
        SelectedMime::Sensitive => {
            tracing::debug!("Skipping clipboard sync: sensitive password manager MIME type detected");
            return Ok(());
        }
        SelectedMime::Image(mime) if sync_images => {
            let raw = match read_wayland_image_bytes(&mime, max_raw_image_bytes).await {
                Ok(b) => b,
                Err(e) => {
                    tracing::debug!(error = %e, "Skipping clipboard image hook payload");
                    return Ok(());
                }
            };
            let effective_max = max_image_bytes.min(HARD_MAX_IMAGE_BYTES);
            let (out_bytes, out_mime, _) =
                match compress_image_to_limit(raw, &mime, effective_max) {
                    Ok(res) => res,
                    Err(e) => {
                        tracing::debug!(error = %e, "Skipping clipboard image after compression error");
                        return Ok(());
                    }
                };
            let mut stream = UnixStream::connect(&sock_path).await?;
            write_uds_frame(&mut stream, UDS_KIND_IMAGE, &out_mime, &out_bytes).await?;
            stream.shutdown().await?;
            Ok(())
        }
        SelectedMime::Text(mime) => {
            let bytes = match read_wayland_text_bytes(&mime, max_text_bytes).await {
                Ok(b) => b,
                Err(e) => {
                    tracing::debug!(error = %e, "Skipping clipboard text hook payload");
                    return Ok(());
                }
            };
            if std::str::from_utf8(&bytes).is_err() {
                return Ok(());
            }
            let mut stream = UnixStream::connect(&sock_path).await?;
            write_uds_frame(&mut stream, UDS_KIND_TEXT, &mime, &bytes).await?;
            stream.shutdown().await?;
            Ok(())
        }
        SelectedMime::Image(_) | SelectedMime::None => Ok(()),
    }
}

#[allow(dead_code)]
pub async fn send_clip_hook_with_limit(
    max_size_bytes: usize,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    send_clip_hook_with_limits(
        max_size_bytes,
        DEFAULT_MAX_IMAGE_BYTES,
        DEFAULT_MAX_RAW_IMAGE_BYTES,
        true,
    )
    .await
}

async fn is_command_available(cmd: &str) -> bool {
    Command::new("which")
        .arg(cmd)
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .await
        .map(|s| s.success())
        .unwrap_or(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_compute_hash_consistency() {
        let h1 = compute_hash("Hello MConnect");
        let h2 = compute_hash("Hello MConnect");
        let h3 = compute_hash("Different string");

        assert_eq!(h1, h2);
        assert_ne!(h1, h3);
    }

    #[tokio::test]
    async fn test_echo_suppression_logic() {
        let text = "Test clipboard payload";
        let hash = compute_hash(text);

        let mut state = ClipboardState::default();
        state.last_set_hash = hash;
        state.suppress_until = Instant::now() + Duration::from_millis(500);

        let now = Instant::now();
        let is_suppressed = (state.last_set_hash == hash && now < state.suppress_until)
            || state.last_desktop_hash == hash;

        assert!(is_suppressed, "Incoming echo must be suppressed during cooldown window");

        let later = Instant::now() + Duration::from_millis(600);
        let is_suppressed_later = (state.last_set_hash == hash && later < state.suppress_until)
            || state.last_desktop_hash == hash;

        assert!(!is_suppressed_later, "After cooldown window, suppression expires");
    }

    #[test]
    fn test_sensitive_mime_types_detection() {
        let normal_mime = "text/plain\ntext/plain;charset=utf-8\n";
        assert!(!is_sensitive_mime_types(normal_mime));

        let kde_password_mime = "text/plain\nx-kde-passwordManagerHint\n";
        assert!(is_sensitive_mime_types(kde_password_mime));

        let moz_password_mime = "text/plain\ntext/x-moz-password\n";
        assert!(is_sensitive_mime_types(moz_password_mime));

        let generic_secret_mime = "application/x-secret\n";
        assert!(is_sensitive_mime_types(generic_secret_mime));
    }

    #[tokio::test]
    async fn test_set_clipboard_with_limit_rejects_oversized() {
        let params = json!({
            "text": "a".repeat(129),
        });
        let svc = ClipboardService::new();
        let rt = crate::runtime_state::RuntimeState::new();
        let err = svc
            .set_clipboard_with_limit(&params, 128, &rt)
            .await
            .expect_err("payload over limit must be rejected");
        assert!(err.contains("129 > 128 bytes"), "unexpected error: {err}");
    }

    #[tokio::test]
    async fn test_read_bounded_bytes_enforces_limit() {
        let mut ok_reader = std::io::Cursor::new(b"hello".to_vec());
        assert_eq!(
            read_bounded_bytes(&mut ok_reader, 5).await.unwrap(),
            Some(b"hello".to_vec())
        );

        let mut too_big = std::io::Cursor::new(b"hello!".to_vec());
        assert_eq!(read_bounded_bytes(&mut too_big, 5).await.unwrap(), None);

        let mut empty = std::io::Cursor::new(Vec::<u8>::new());
        assert_eq!(read_bounded_bytes(&mut empty, 5).await.unwrap(), None);
    }

    #[tokio::test]
    async fn test_clipboard_setter_times_out_and_kills_child() {
        let start = Instant::now();
        let err = run_clipboard_setter("sleep", &["10"], "test", Duration::from_millis(120))
            .await
            .expect_err("hanging clipboard setter must time out");
        assert!(err.contains("Timed out"), "unexpected error: {err}");
        assert!(start.elapsed() < Duration::from_secs(2));
    }
}

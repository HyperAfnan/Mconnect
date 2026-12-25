#![allow(clippy::collapsible_if)]

use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::ffi::OsStr;
use std::io::Write;
use std::path::{Component, Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, LazyLock};
use std::time::{Duration, Instant};
use tokio::sync::Mutex;
use tracing::{debug, info, warn};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
pub struct DiscordState {
    pub in_vc: bool,
    pub channel_title: Option<String>,
    pub is_recording: bool,
    pub is_mic_active: bool,
}

static IS_RECORDING: AtomicBool = AtomicBool::new(false);
static IS_MIC_ACTIVE: AtomicBool = AtomicBool::new(false);

static RECORD_CHILD: LazyLock<Arc<Mutex<Option<Child>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

use crate::actions::jitter_buffer::JitterBuffer;

static MIC_STDIN: LazyLock<Arc<Mutex<Option<ChildStdin>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

static MIC_MODULE_IDS: LazyLock<Arc<Mutex<Vec<String>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(Vec::new())));

static PACAT_CHILD: LazyLock<Arc<Mutex<Option<Child>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

/// 20 ms of 48 kHz mono s16le PCM.
const MIC_FRAME_BYTES: usize = 1920;
const MIC_FRAME_SAMPLES: usize = 960;

/// Concealment frame pushed when an Opus packet cannot be decoded.
static SILENCE_FRAME: [u8; MIC_FRAME_BYTES] = [0u8; MIC_FRAME_BYTES];

static OPUS_DECODE_ERRORS: AtomicU64 = AtomicU64::new(0);

static JITTER_BUFFER: LazyLock<Arc<JitterBuffer>> = LazyLock::new(|| {
    // 3 chunks prebuffer (60ms), 8 chunks max (160ms)
    Arc::new(JitterBuffer::new(MIC_FRAME_BYTES, 3, 8))
});

static FEEDER_ABORT: LazyLock<Arc<Mutex<Option<tokio::task::AbortHandle>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

static OPUS_DECODER: LazyLock<Arc<Mutex<Option<opus::Decoder>>>> = LazyLock::new(|| {
    let dec = opus::Decoder::new(48000, opus::Channels::Mono).ok();
    Arc::new(Mutex::new(dec))
});

static MIC_CHUNK_COUNTER: std::sync::atomic::AtomicU64 =
    std::sync::atomic::AtomicU64::new(0);

/// How long Discord may report "not in a VC" before capture is torn down.
/// Discord recreates its recStream on device changes, so a short absence is normal.
const VC_LEAVE_GRACE: Duration = Duration::from_secs(10);

/// Timestamp of the last poll that saw an active Discord voice channel.
static LAST_VC_SEEN_AT: LazyLock<std::sync::Mutex<Option<Instant>>> =
    LazyLock::new(|| std::sync::Mutex::new(None));

fn note_vc_seen() {
    if let Ok(mut lock) = LAST_VC_SEEN_AT.lock() {
        *lock = Some(Instant::now());
    }
}

fn clear_vc_tracking() {
    if let Ok(mut lock) = LAST_VC_SEEN_AT.lock() {
        *lock = None;
    }
}

fn vc_absence_elapsed() -> Option<Duration> {
    LAST_VC_SEEN_AT
        .lock()
        .ok()
        .and_then(|guard| guard.map(|at| at.elapsed()))
}

fn absence_exceeded_grace(elapsed: Option<Duration>) -> bool {
    elapsed.is_some_and(|elapsed| elapsed >= VC_LEAVE_GRACE)
}

/// Registers a VC the user was already in when capture started, so leaving shortly
/// after starting (before the next metrics tick) is still detected.
fn note_activity_started() {
    if detect_discord_state().in_vc {
        note_vc_seen();
    }
}

/// Detects whether Discord is currently in an active voice channel and reads channel title
pub fn detect_discord_state() -> DiscordState {
    let mut in_vc = false;

    // 1. Check PipeWire source outputs for active Discord recStream
    if let Ok(output) = Command::new("pactl").arg("list").arg("source-outputs").output() {
        let text = String::from_utf8_lossy(&output.stdout);
        for block in text.split("Source Output #") {
            if block.contains("application.process.binary = \"Discord\"")
                && block.contains("media.name = \"recStream\"")
                && block.contains("Corked: no")
            {
                in_vc = true;
                break;
            }
        }
    }

    // 2. Fetch active window title from Niri if in VC
    let channel_title = if in_vc {
        extract_discord_title()
    } else {
        None
    };

    DiscordState {
        in_vc,
        channel_title,
        is_recording: IS_RECORDING.load(Ordering::SeqCst),
        is_mic_active: IS_MIC_ACTIVE.load(Ordering::SeqCst),
    }
}

fn extract_discord_title() -> Option<String> {
    let output = Command::new("niri").arg("msg").arg("windows").output().ok()?;
    let text = String::from_utf8_lossy(&output.stdout);
    for line in text.lines() {
        if line.contains("Title: \"") && line.contains(" - Discord\"") {
            if let Some(after) = line.split("Title: \"").nth(1) {
                if let Some(title) = after.rsplit(" - Discord\"").nth(1) {
                    return Some(title.trim().to_string());
                }
            }
        }
    }
    None
}

static ACTIVE_SESSION_ID: LazyLock<Arc<Mutex<Option<String>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

static EVENT_TX: LazyLock<Arc<Mutex<Option<tokio::sync::broadcast::Sender<crate::protocol::WireMessage>>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

pub async fn set_event_broadcaster(tx: tokio::sync::broadcast::Sender<crate::protocol::WireMessage>) {
    let mut lock = EVENT_TX.lock().await;
    *lock = Some(tx);
}

pub fn encode_base64(data: &[u8]) -> String {
    const CHARSET: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut result = String::with_capacity((data.len() + 2) / 3 * 4);
    for chunk in data.chunks(3) {
        let b0 = chunk[0] as u32;
        let b1 = if chunk.len() > 1 { chunk[1] as u32 } else { 0 };
        let b2 = if chunk.len() > 2 { chunk[2] as u32 } else { 0 };
        let triple = (b0 << 16) | (b1 << 8) | b2;

        result.push(CHARSET[((triple >> 18) & 0x3F) as usize] as char);
        result.push(CHARSET[((triple >> 12) & 0x3F) as usize] as char);
        if chunk.len() > 1 {
            result.push(CHARSET[((triple >> 6) & 0x3F) as usize] as char);
        } else {
            result.push('=');
        }
        if chunk.len() > 2 {
            result.push(CHARSET[(triple & 0x3F) as usize] as char);
        } else {
            result.push('=');
        }
    }
    result
}

const RECORDINGS_BASE_DIR: &str = "/tmp/mconnect_recordings";

/// Tracks recording sessions and chunk indices created and dispatched by this daemon.
static OWNED_RECORDING_CHUNKS: LazyLock<std::sync::Mutex<HashMap<String, HashSet<usize>>>> =
    LazyLock::new(|| std::sync::Mutex::new(HashMap::new()));

fn recordings_base_dir() -> PathBuf {
    PathBuf::from(RECORDINGS_BASE_DIR)
}

/// Strict allowlist for recording session IDs (`^vc_[0-9]{1,20}$`) plus single normal path component check.
fn validate_session_id(session_id: &str) -> Result<(), String> {
    let digits = session_id
        .strip_prefix("vc_")
        .ok_or_else(|| "Invalid 'session_id' format".to_string())?;
    if digits.is_empty() || digits.len() > 20 || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return Err("Invalid 'session_id' format".to_string());
    }
    let mut components = Path::new(session_id).components();
    match (components.next(), components.next()) {
        (Some(Component::Normal(_)), None) => Ok(()),
        _ => Err("Invalid 'session_id' path component".to_string()),
    }
}

fn register_owned_session(session_id: &str) {
    if let Ok(mut map) = OWNED_RECORDING_CHUNKS.lock() {
        map.entry(session_id.to_string()).or_default();
    }
}

fn register_owned_chunk(session_id: &str, chunk_index: usize) {
    if let Ok(mut map) = OWNED_RECORDING_CHUNKS.lock() {
        map.entry(session_id.to_string())
            .or_default()
            .insert(chunk_index);
    }
}

fn take_owned_chunk(session_id: &str, chunk_index: usize) -> bool {
    if let Ok(mut map) = OWNED_RECORDING_CHUNKS.lock() {
        if let Some(chunks) = map.get_mut(session_id) {
            return chunks.remove(&chunk_index);
        }
    }
    false
}

fn remove_owned_session_if_empty(session_id: &str) {
    if let Ok(mut map) = OWNED_RECORDING_CHUNKS.lock() {
        if map.get(session_id).is_some_and(HashSet::is_empty) {
            map.remove(session_id);
        }
    }
}

fn validate_contained_session_dir(base_dir: &Path, session_id: &str) -> Result<PathBuf, String> {
    let base_meta = std::fs::symlink_metadata(base_dir)
        .map_err(|e| format!("Recordings directory unavailable: {e}"))?;
    if base_meta.file_type().is_symlink() || !base_meta.file_type().is_dir() {
        return Err("Recordings base directory is not a regular directory".to_string());
    }

    let session_dir = base_dir.join(session_id);
    let session_meta = std::fs::symlink_metadata(&session_dir)
        .map_err(|e| format!("Session directory unavailable: {e}"))?;
    if session_meta.file_type().is_symlink() || !session_meta.file_type().is_dir() {
        return Err("Refusing to access symlinked or non-directory session path".to_string());
    }

    let canon_base = std::fs::canonicalize(base_dir)
        .map_err(|e| format!("Failed to resolve recordings directory: {e}"))?;
    let canon_session = std::fs::canonicalize(&session_dir)
        .map_err(|e| format!("Failed to resolve session directory: {e}"))?;

    if canon_session.parent() != Some(canon_base.as_path())
        || canon_session.file_name() != Some(OsStr::new(session_id))
    {
        return Err("Session directory escaped recordings root".to_string());
    }

    Ok(canon_session)
}

fn validate_contained_chunk_path(
    canon_session: &Path,
    chunk_index: usize,
) -> Result<Option<PathBuf>, String> {
    let chunk_name = format!("chunk_{:04}.opus", chunk_index);
    let chunk_path = canon_session.join(&chunk_name);
    let meta = match std::fs::symlink_metadata(&chunk_path) {
        Ok(m) => m,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(e) => return Err(format!("Failed to inspect chunk file: {e}")),
    };
    if meta.file_type().is_symlink() || !meta.file_type().is_file() {
        return Err("Refusing to delete symlinked or non-regular chunk file".to_string());
    }
    let canon_chunk = std::fs::canonicalize(&chunk_path)
        .map_err(|e| format!("Failed to resolve chunk file: {e}"))?;
    if canon_chunk.parent() != Some(canon_session)
        || canon_chunk.file_name() != Some(OsStr::new(&chunk_name))
    {
        return Err("Chunk path escaped session directory".to_string());
    }
    Ok(Some(canon_chunk))
}

async fn send_recording_chunk(session_id: &str, chunk_index: usize, is_last: bool, data_b64: &str) {
    register_owned_chunk(session_id, chunk_index);
    let lock = EVENT_TX.lock().await;
    if let Some(tx) = lock.as_ref() {
        let msg = crate::protocol::WireMessage {
            msg_type: "event".to_string(),
            id: None,
            payload: Some(serde_json::json!({
                "event_type": "discord_recording_chunk",
                "data": {
                    "session_id": session_id,
                    "chunk_index": chunk_index,
                    "is_last": is_last,
                    "data_b64": data_b64
                }
            })),
        };
        let _ = tx.send(msg);
    }
}

fn ensure_audio_devices() {
    // Unmute default sink and source
    let _ = Command::new("pactl").args(["set-sink-mute", "@DEFAULT_SINK@", "0"]).status();
    let _ = Command::new("pactl").args(["set-source-mute", "@DEFAULT_SOURCE@", "0"]).status();

    // Check if default source is missing or pointing to idle virtual sink
    if let Ok(out) = Command::new("pactl").arg("get-default-source").output() {
        let src = String::from_utf8_lossy(&out.stdout).trim().to_string();
        if src.contains("audiorelay") || src.is_empty() {
            // Restore duplex card profile on built-in card if present
            let _ = Command::new("pactl")
                .args(["set-card-profile", "alsa_card.pci-0000_00_1f.3", "output:analog-stereo+input:analog-stereo"])
                .status();
            let _ = Command::new("pactl")
                .args(["set-default-source", "alsa_input.pci-0000_00_1f.3.analog-stereo"])
                .status();
        }
    }
}

fn spawn_vc_ffmpeg(
    session_id: &str,
    start_segment: usize,
    is_phone_mic_active: bool,
) -> Result<std::process::Child, String> {
    let session_dir = recordings_base_dir().join(session_id);
    let _ = std::fs::create_dir_all(&session_dir);
    let pattern = session_dir.join("chunk_%04d.opus");
    let pattern_str = pattern.to_string_lossy().to_string();

    if is_phone_mic_active {
        info!(session = %session_id, start_segment = start_segment, "Spawning ffmpeg dual-stream recording (desktop sink monitor + phone mic desx_mic)");
        let spawn_res = Command::new("ffmpeg")
            .arg("-y")
            .arg("-f").arg("pulse")
            .arg("-i").arg("@DEFAULT_SINK@.monitor")
            .arg("-f").arg("pulse")
            .arg("-i").arg("desx_mic")
            .arg("-filter_complex").arg("amix=inputs=2:duration=longest:dropout_transition=0:normalize=0")
            .arg("-c:a").arg("libopus")
            .arg("-b:a").arg("64k")
            .arg("-f").arg("segment")
            .arg("-segment_time").arg("10")
            .arg("-segment_start_number").arg(start_segment.to_string())
            .arg("-reset_timestamps").arg("1")
            .arg(&pattern_str)
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn();

        match spawn_res {
            Ok(child) => return Ok(child),
            Err(e) => {
                warn!("Failed to spawn ffmpeg with phone mic desx_mic: {}, falling back to sink monitor only", e);
            }
        }
    }

    info!(session = %session_id, start_segment = start_segment, "Spawning ffmpeg single-stream recording (desktop sink monitor only; mic excluded)");
    Command::new("ffmpeg")
        .arg("-y")
        .arg("-f").arg("pulse")
        .arg("-i").arg("@DEFAULT_SINK@.monitor")
        .arg("-c:a").arg("libopus")
        .arg("-b:a").arg("64k")
        .arg("-f").arg("segment")
        .arg("-segment_time").arg("10")
        .arg("-segment_start_number").arg(start_segment.to_string())
        .arg("-reset_timestamps").arg("1")
        .arg(&pattern_str)
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn ffmpeg: {}", e))
}

async fn switch_recording_stream(is_phone_mic_active: bool) {
    if !IS_RECORDING.load(Ordering::SeqCst) {
        return;
    }

    let session_id = {
        let sess_lock = ACTIVE_SESSION_ID.lock().await;
        match sess_lock.as_ref() {
            Some(id) => id.clone(),
            None => return,
        }
    };

    let session_dir = recordings_base_dir().join(&session_id);
    let next_chunk = if let Ok(entries) = std::fs::read_dir(&session_dir) {
        entries
            .filter_map(|e| e.ok().map(|e| e.path()))
            .filter_map(|p| {
                p.file_name()
                    .and_then(|n| n.to_str())
                    .and_then(|s| s.strip_prefix("chunk_"))
                    .and_then(|s| s.strip_suffix(".opus"))
                    .and_then(|s| s.parse::<usize>().ok())
            })
            .max()
            .map(|max_idx| max_idx + 1)
            .unwrap_or(0)
    } else {
        0
    };

    let mut lock = RECORD_CHILD.lock().await;
    if let Some(mut old_child) = lock.take() {
        if let Some(mut stdin) = old_child.stdin.take() {
            let _ = stdin.write_all(b"q");
            let _ = stdin.flush();
        }
        let _ = old_child.wait();
    }

    match spawn_vc_ffmpeg(&session_id, next_chunk, is_phone_mic_active) {
        Ok(new_child) => {
            *lock = Some(new_child);
            info!(session = %session_id, next_chunk = next_chunk, is_phone_mic = is_phone_mic_active, "Switched VC recording stream configuration dynamically");
        }
        Err(e) => {
            warn!(session = %session_id, error = %e, "Failed to switch VC recording stream dynamically");
        }
    }
}

/// Starts recording of Discord VC (segmented 10s chunks synced to phone)
pub async fn start_vc_record() -> Result<String, String> {
    let mut lock = RECORD_CHILD.lock().await;
    if lock.is_some() {
        return Ok("VC recording is already active".to_string());
    }

    note_activity_started();

    let timestamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);

    let session_id = format!("vc_{}", timestamp);
    let session_dir = recordings_base_dir().join(&session_id);
    let _ = std::fs::create_dir_all(&session_dir);
    register_owned_session(&session_id);

    {
        let mut sess_lock = ACTIVE_SESSION_ID.lock().await;
        *sess_lock = Some(session_id.clone());
    }

    info!(session = %session_id, "Starting Discord VC 10-second segmented recording synced to phone");

    ensure_audio_devices();

    let is_phone_mic = IS_MIC_ACTIVE.load(Ordering::SeqCst);
    let child = spawn_vc_ffmpeg(&session_id, 0, is_phone_mic)?;

    *lock = Some(child);
    IS_RECORDING.store(true, Ordering::SeqCst);
    crate::runtime_state::set_recording_active(true);

    let notif_msg = if is_phone_mic {
        "Recording Discord VC + Phone Mic (streaming 10s chunks to phone)"
    } else {
        "Recording Discord VC only (streaming 10s chunks to phone)"
    };

    let _ = Command::new("notify-send")
        .arg("-i").arg("media-record")
        .arg("MConnect Call Recording")
        .arg(notif_msg)
        .spawn();

    // Spawn chunk dispatcher task watching for completed 10s chunks
    let session_id_clone = session_id.clone();
    let session_dir_clone = session_dir.clone();
    tokio::spawn(async move {
        let mut next_chunk_to_send = 0usize;
        while IS_RECORDING.load(Ordering::SeqCst) {
            tokio::time::sleep(std::time::Duration::from_millis(1000)).await;
            let next_target = session_dir_clone.join(format!("chunk_{:04}.opus", next_chunk_to_send + 1));
            // When chunk N+1 appears, chunk N is closed and complete
            if next_target.exists() {
                let current_chunk = session_dir_clone.join(format!("chunk_{:04}.opus", next_chunk_to_send));
                if current_chunk.exists() {
                    if let Ok(bytes) = std::fs::read(&current_chunk) {
                        let b64 = encode_base64(&bytes);
                        info!(chunk = next_chunk_to_send, session = %session_id_clone, bytes = bytes.len(), "Broadcasting 10s recording segment to phone");
                        send_recording_chunk(&session_id_clone, next_chunk_to_send, false, &b64).await;
                        next_chunk_to_send += 1;
                    }
                }
            }
        }
    });

    Ok(format!("Started segmented VC recording (session {})", session_id))
}

/// Stops active VC recording cleanly and notifies user
pub async fn stop_vc_record() -> Result<String, String> {
    stop_vc_record_internal(true).await
}

/// Stops VC recording. With `sync_to_phone = false` the remaining segments are
/// kept on the desktop instead of being broadcast to a client that is gone.
async fn stop_vc_record_internal(sync_to_phone: bool) -> Result<String, String> {
    let mut lock = RECORD_CHILD.lock().await;
    let mut child = match lock.take() {
        Some(c) => c,
        None => return Ok("No active recording to stop".to_string()),
    };

    IS_RECORDING.store(false, Ordering::SeqCst);
    crate::runtime_state::set_recording_active(false);

    // Send 'q' to stdin to finalize ffmpeg gracefully
    if let Some(mut stdin) = child.stdin.take() {
        let _ = stdin.write_all(b"q");
        let _ = stdin.flush();
    }

    let _ = child.wait();

    let session_id = {
        let mut sess_lock = ACTIVE_SESSION_ID.lock().await;
        sess_lock.take()
    };

    if sync_to_phone {
        if let Some(session_id) = session_id {
            let session_dir = recordings_base_dir().join(&session_id);
            // Find remaining chunks in directory and send final chunk
            if let Ok(entries) = std::fs::read_dir(&session_dir) {
                let mut files: Vec<PathBuf> = entries
                    .filter_map(|e| e.ok().map(|e| e.path()))
                    .filter(|p| p.extension().map_or(false, |ext| ext == "opus"))
                    .collect();
                files.sort();

                let total = files.len();
                for (idx, file) in files.iter().enumerate() {
                    if let Some(filename) = file.file_name().and_then(|f| f.to_str()) {
                        if let Some(idx_str) = filename.strip_prefix("chunk_").and_then(|s| s.strip_suffix(".opus")) {
                            if let Ok(chunk_idx) = idx_str.parse::<usize>() {
                                if let Ok(bytes) = std::fs::read(file) {
                                    let b64 = encode_base64(&bytes);
                                    let is_last = idx == total - 1;
                                    info!(chunk = chunk_idx, is_last = is_last, session = %session_id, bytes = bytes.len(), "Broadcasting final recording segment to phone");
                                    send_recording_chunk(&session_id, chunk_idx, is_last, &b64).await;
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    let (notif_body, result) = if sync_to_phone {
        (
            "Recording finalized and uploaded to phone",
            "Recording stopped and synced to phone",
        )
    } else {
        (
            "Recording stopped (phone disconnected) — segments kept in /tmp/mconnect_recordings",
            "Recording stopped; segments kept on desktop",
        )
    };

    let _ = Command::new("notify-send")
        .arg("-i").arg("document-save")
        .arg("MConnect Call Recording")
        .arg(notif_body)
        .spawn();

    info!(synced_to_phone = sync_to_phone, "Discord VC recording finalized");
    Ok(result.to_string())
}

/// Single reconciliation entry point: stops the phone microphone and/or VC
/// recording once Discord has reported "not in a VC" for longer than
/// [`VC_LEAVE_GRACE`]. Returns true when something was actually torn down.
pub async fn reconcile_state(in_vc: bool) -> bool {
    if in_vc {
        note_vc_seen();
        return false;
    }

    if !absence_exceeded_grace(vc_absence_elapsed()) {
        return false;
    }

    let recording = IS_RECORDING.load(Ordering::SeqCst);
    let mic_active = IS_MIC_ACTIVE.load(Ordering::SeqCst);
    if !recording && !mic_active {
        clear_vc_tracking();
        return false;
    }

    warn!(
        recording = recording,
        mic_active = mic_active,
        grace_secs = VC_LEAVE_GRACE.as_secs(),
        "Discord VC absent past grace period; reconciling capture state"
    );

    if recording {
        if let Err(err) = stop_vc_record_internal(true).await {
            warn!(error = %err, "Failed to stop VC recording during reconciliation");
        }
    }
    if mic_active {
        if let Err(err) = stop_phone_mic().await {
            warn!(error = %err, "Failed to stop phone mic during reconciliation");
        }
    }

    clear_vc_tracking();
    true
}

/// Everything that depends on a connected phone (recordings are streamed to it,
/// the mic is fed by it) is torn down when the client goes away.
pub async fn reconcile_client_disconnect() {
    if IS_RECORDING.load(Ordering::SeqCst) {
        if let Err(err) = stop_vc_record_internal(false).await {
            warn!(error = %err, "Failed to stop VC recording after client disconnect");
        }
    }
    if IS_MIC_ACTIVE.load(Ordering::SeqCst) {
        if let Err(err) = stop_phone_mic().await {
            warn!(error = %err, "Failed to stop phone mic after client disconnect");
        }
    }
    clear_vc_tracking();
}

pub async fn handle_chunk_ack(params: &serde_json::Value) -> Result<String, String> {
    handle_chunk_ack_in_base(&recordings_base_dir(), params).await
}

async fn handle_chunk_ack_in_base(
    base_dir: &Path,
    params: &serde_json::Value,
) -> Result<String, String> {
    let session_id = params
        .get("session_id")
        .or_else(|| params.get("params").and_then(|p| p.get("session_id")))
        .and_then(|v| v.as_str())
        .ok_or_else(|| "Missing 'session_id' parameter".to_string())?;

    validate_session_id(session_id)?;

    let chunk_index = params
        .get("chunk_index")
        .or_else(|| params.get("params").and_then(|p| p.get("chunk_index")))
        .and_then(|v| v.as_u64())
        .and_then(|n| usize::try_from(n).ok())
        .ok_or_else(|| "Missing or invalid 'chunk_index' parameter".to_string())?;

    if !take_owned_chunk(session_id, chunk_index) {
        return Err(format!(
            "Unknown or already acknowledged chunk {} for session {}",
            chunk_index, session_id
        ));
    }

    let canon_session = validate_contained_session_dir(base_dir, session_id)?;
    if let Some(chunk_path) = validate_contained_chunk_path(&canon_session, chunk_index)? {
        match std::fs::remove_file(&chunk_path) {
            Ok(()) => {
                info!(session = %session_id, chunk = chunk_index, "Phone acknowledged chunk: deleted temporary file from desktop");
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(e) => return Err(format!("Failed to remove chunk file: {e}")),
        }
    }

    let is_active_session = {
        let sess_lock = ACTIVE_SESSION_ID.lock().await;
        sess_lock.as_deref() == Some(session_id)
    };

    if !is_active_session {
        let verified_dir = validate_contained_session_dir(base_dir, session_id)?;
        if let Ok(mut entries) = std::fs::read_dir(&verified_dir) {
            if entries.next().is_none() {
                match std::fs::remove_dir(&verified_dir) {
                    Ok(()) => {
                        info!(session = %session_id, "All chunks synced and removed; cleaned up temporary desktop session directory");
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
                    Err(e) => {
                        warn!(session = %session_id, error = %e, "Failed to remove empty session directory");
                    }
                }
            }
        }
        remove_owned_session_if_empty(session_id);
    }

    Ok(format!("Chunk {} for session {} acknowledged and removed", chunk_index, session_id))
}

pub async fn toggle_vc_record() -> Result<String, String> {
    if IS_RECORDING.load(Ordering::SeqCst) {
        stop_vc_record().await
    } else {
        start_vc_record().await
    }
}

/// Finds the best physical microphone source name (e.g. built-in laptop mic)
pub fn get_physical_microphone() -> Option<String> {
    if let Ok(output) = Command::new("pactl").args(["list", "short", "sources"]).output() {
        let text = String::from_utf8_lossy(&output.stdout);
        for line in text.lines() {
            let parts: Vec<&str> = line.split_whitespace().collect();
            if parts.len() >= 2 {
                let name = parts[1];
                if !name.ends_with(".monitor")
                    && !name.contains("desx")
                    && !name.contains("audiorelay")
                    && !name.contains("null")
                    && name.starts_with("alsa_input")
                {
                    return Some(name.to_string());
                }
            }
        }
    }
    None
}

/// Redirects any active Discord / WebRTC voice capture stream to a specific source
pub fn redirect_discord_capture(target_source: &str) {
    if let Ok(output) = Command::new("pactl").args(["list", "source-outputs"]).output() {
        let text = String::from_utf8_lossy(&output.stdout);
        let mut current_id: Option<String> = None;
        let mut is_discord = false;

        for line in text.lines() {
            let trimmed = line.trim();
            if trimmed.starts_with("Source Output #") {
                if is_discord {
                    if let Some(id) = current_id.take() {
                        let _ = Command::new("pactl")
                            .args(["move-source-output", &id, target_source])
                            .status();
                    }
                }
                current_id = trimmed.strip_prefix("Source Output #").map(|s| s.trim().to_string());
                is_discord = false;
            } else if trimmed.contains("application.process.binary = \"Discord\"")
                || trimmed.contains("application.name = \"WEBRTC VoiceEngine\"")
            {
                is_discord = true;
            }
        }
        if is_discord {
            if let Some(id) = current_id {
                let _ = Command::new("pactl")
                    .args(["move-source-output", &id, target_source])
                    .status();
            }
        }
    }
}

/// Checks whether the permanent virtual mic nodes already exist in PipeWire
fn has_virtual_mic_nodes() -> bool {
    let sources = Command::new("pactl")
        .args(["list", "short", "sources"])
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).to_string())
        .unwrap_or_default();
    let sinks = Command::new("pactl")
        .args(["list", "short", "sinks"])
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).to_string())
        .unwrap_or_default();

    let has_source = sources.lines().any(|l| l.split_whitespace().nth(1) == Some("desx_mic"));
    let has_sink = sinks.lines().any(|l| l.split_whitespace().nth(1) == Some("desx_mic_sink"));
    has_source && has_sink
}

/// Ensures the virtual mic nodes exist, creating them dynamically only if permanent config is absent
async fn ensure_virtual_mic() -> Result<(), String> {
    if has_virtual_mic_nodes() {
        debug!("Static MConnect virtual microphone nodes already present");
        return Ok(());
    }

    // Dynamic fallback when ~/.config/pipewire/pipewire.conf.d/50-mconnect-mic.conf is absent
    let sink_out = Command::new("pactl")
        .arg("load-module")
        .arg("module-null-sink")
        .arg("sink_name=desx_mic_sink")
        .arg("sink_properties=device.description=\"desx_Mic_Sink\"")
        .arg("rate=48000")
        .arg("channels=1")
        .arg("channel_map=mono")
        .output()
        .map_err(|e| format!("Failed to load null sink module: {}", e))?;

    let sink_mod_id = String::from_utf8_lossy(&sink_out.stdout).trim().to_string();
    if !sink_mod_id.chars().all(|c| c.is_ascii_digit()) || sink_mod_id.is_empty() {
        warn!(output = %sink_mod_id, "Failed to load desx_mic_sink");
        return Err(format!("Failed to load null sink: {}", sink_mod_id));
    }

    let remap_out = Command::new("pactl")
        .arg("load-module")
        .arg("module-remap-source")
        .arg("master=desx_mic_sink.monitor")
        .arg("source_name=desx_mic")
        .arg("source_properties=device.description=\"desx_Phone_Microphone\"")
        .arg("channels=2")
        .arg("channel_map=front-left,front-right")
        .output()
        .map_err(|e| format!("Failed to load remap source module: {}", e))?;

    let remap_mod_id = String::from_utf8_lossy(&remap_out.stdout).trim().to_string();
    if !remap_mod_id.chars().all(|c| c.is_ascii_digit()) || remap_mod_id.is_empty() {
        let _ = Command::new("pactl").arg("unload-module").arg(&sink_mod_id).status();
        warn!(output = %remap_mod_id, "Failed to load desx_mic remap source");
        return Err(format!("Failed to load remap source: {}", remap_mod_id));
    }

    let mut mod_lock = MIC_MODULE_IDS.lock().await;
    mod_lock.clear();
    mod_lock.push(remap_mod_id);
    mod_lock.push(sink_mod_id);

    Ok(())
}

/// Sets up PipeWire virtual microphone sink, remaps to true source, and launches pacat feeder
pub async fn start_phone_mic() -> Result<String, String> {
    let mut stdin_lock = MIC_STDIN.lock().await;
    if stdin_lock.is_some() {
        return Ok("Phone microphone is already active".to_string());
    }

    note_activity_started();

    // 0. Clean up any stale pacat feeder processes first
    let _ = Command::new("pkill").arg("-9").arg("-f").arg("pacat.*desx_mic").status();

    // 1. Ensure virtual microphone exists (prefers static PipeWire node)
    ensure_virtual_mic().await?;

    // 2. Set default source to 'desx_mic'
    let _ = Command::new("pactl")
        .arg("set-default-source")
        .arg("desx_mic")
        .status();

    // 3. Normalize volume to 100% and ensure unmuted on both sink and source
    let _ = Command::new("pactl").args(["set-sink-volume", "desx_mic_sink", "100%"]).status();
    let _ = Command::new("pactl").args(["set-source-volume", "desx_mic", "100%"]).status();
    let _ = Command::new("pactl").args(["set-sink-mute", "desx_mic_sink", "0"]).status();
    let _ = Command::new("pactl").args(["set-source-mute", "desx_mic", "0"]).status();

    // 4. Actively redirect Discord voice capture stream to desx_mic
    redirect_discord_capture("desx_mic");

    // 5. Spawn pacat feeder reading from stdin into desx_mic_sink with 100ms latency headroom
    let mut child = Command::new("pacat")
        .arg("--playback")
        .arg("--device=desx_mic_sink")
        .arg("--format=s16le")
        .arg("--rate=48000")
        .arg("--channels=1")
        .arg("--latency-msec=100")
        .arg("--process-time-msec=40")
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn pacat: {}", e))?;

    if let Some(stdin) = child.stdin.take() {
        *stdin_lock = Some(stdin);
        {
            let mut pacat_lock = PACAT_CHILD.lock().await;
            *pacat_lock = Some(child);
        }
        IS_MIC_ACTIVE.store(true, Ordering::SeqCst);
        crate::runtime_state::set_mic_active(true);
        MIC_CHUNK_COUNTER.store(0, Ordering::SeqCst);

        // Reset jitter buffer and reinitialize Opus decoder
        JITTER_BUFFER.reset();
        {
            let mut dec_lock = OPUS_DECODER.lock().await;
            *dec_lock = opus::Decoder::new(48000, opus::Channels::Mono).ok();
        }

        // Spawn high-cadence feeder task running at exact 20ms interval
        let feeder_jb = Arc::clone(&JITTER_BUFFER);
        let feeder_task = tokio::spawn(async move {
            let mut interval = tokio::time::interval(std::time::Duration::from_millis(20));
            interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

            while IS_MIC_ACTIVE.load(Ordering::SeqCst) {
                interval.tick().await;
                let frame = feeder_jb.pop_frame();
                let mut lock = MIC_STDIN.lock().await;
                if let Some(stdin) = lock.as_mut() {
                    if stdin.write_all(&frame).is_err() || stdin.flush().is_err() {
                        break;
                    }
                } else {
                    break;
                }
            }
        });

        {
            let mut abort_lock = FEEDER_ABORT.lock().await;
            *abort_lock = Some(feeder_task.abort_handle());
        }

        let _ = Command::new("notify-send")
            .arg("-i").arg("audio-input-microphone")
            .arg("MConnect Phone Microphone")
            .arg("Phone is now streaming microphone input to desktop")
            .spawn();

        info!("Phone microphone active and feeding into desx_mic via desx_mic_sink (jitter buffer + opus decoder active)");
        switch_recording_stream(true).await;
        Ok("Phone microphone activated".to_string())
    } else {
        Err("Failed to open pacat stdin".to_string())
    }
}

/// Wire framing for phone-mic binary frames.
enum WireFrame<'a> {
    Opus(&'a [u8]),
    Pcm(&'a [u8]),
}

/// Splits the 1-byte wire prefix from an audio frame. `0x01` is always Opus and
/// `0x00` is always prefixed PCM; any other leading byte is legacy un-prefixed PCM.
fn classify_frame(chunk: &[u8]) -> Option<WireFrame<'_>> {
    match *chunk.first()? {
        0x01 if chunk.len() > 1 => Some(WireFrame::Opus(&chunk[1..])),
        0x00 if chunk.len() > 1 => Some(WireFrame::Pcm(&chunk[1..])),
        0x01 | 0x00 => None,
        _ => Some(WireFrame::Pcm(chunk)),
    }
}

fn push_pcm_frame(pcm_data: &[u8]) {
    let count = MIC_CHUNK_COUNTER.fetch_add(1, Ordering::SeqCst);
    if count % 50 == 0 {
        let mut sum_squares = 0.0f64;
        let mut samples = 0usize;
        for c in pcm_data.chunks_exact(2) {
            let sample = i16::from_le_bytes([c[0], c[1]]) as f64;
            sum_squares += sample * sample;
            samples += 1;
        }
        let rms = if samples > 0 { (sum_squares / samples as f64).sqrt() } else { 0.0 };
        info!(chunk_num = count, bytes = pcm_data.len(), queued_chunks = JITTER_BUFFER.len(), rms = format!("{:.1}", rms), "Buffered raw PCM phone mic chunk");
    }
    JITTER_BUFFER.push(pcm_data);
}

async fn decode_opus_frame(opus_data: &[u8]) {
    let mut pcm_out = vec![0i16; MIC_FRAME_SAMPLES];

    let decoded = {
        let mut dec_lock = OPUS_DECODER.lock().await;
        dec_lock
            .as_mut()
            .and_then(|decoder| decoder.decode(opus_data, &mut pcm_out, false).ok())
    };

    let Some(samples) = decoded else {
        // Never reinterpret the compressed payload as PCM: that produced a
        // full-scale noise burst on a single corrupt frame.
        let errors = OPUS_DECODE_ERRORS.fetch_add(1, Ordering::SeqCst) + 1;
        if errors == 1 || errors % 100 == 0 {
            warn!(
                errors = errors,
                bytes = opus_data.len(),
                "Dropping undecodable Opus frame; inserting concealment silence"
            );
        }
        JITTER_BUFFER.push(&SILENCE_FRAME);
        return;
    };

    let mut byte_buf = Vec::with_capacity(samples * 2);
    for s in &pcm_out[..samples] {
        byte_buf.extend_from_slice(&s.to_le_bytes());
    }

    let count = MIC_CHUNK_COUNTER.fetch_add(1, Ordering::SeqCst);
    if count % 50 == 0 {
        let mut sum_squares = 0.0f64;
        for &sample in &pcm_out[..samples] {
            let val = sample as f64;
            sum_squares += val * val;
        }
        let rms = if samples > 0 { (sum_squares / samples as f64).sqrt() } else { 0.0 };
        info!(chunk_num = count, opus_bytes = opus_data.len(), pcm_samples = samples, queued_chunks = JITTER_BUFFER.len(), rms = format!("{:.1}", rms), "Decoded Opus phone mic frame");
    }
    JITTER_BUFFER.push(&byte_buf);
}

/// Writes an incoming binary audio frame (Opus-compressed or raw PCM) to the
/// adaptive jitter buffer.
pub async fn write_phone_mic_chunk(chunk: &[u8]) {
    if !IS_MIC_ACTIVE.load(Ordering::SeqCst) {
        return;
    }

    match classify_frame(chunk) {
        None => {}
        Some(WireFrame::Opus(opus_data)) => decode_opus_frame(opus_data).await,
        Some(WireFrame::Pcm(pcm_data)) => push_pcm_frame(pcm_data),
    }
}

/// Stops phone microphone and cleans up PipeWire modules
pub async fn stop_phone_mic() -> Result<String, String> {
    switch_recording_stream(false).await;
    IS_MIC_ACTIVE.store(false, Ordering::SeqCst);
    crate::runtime_state::set_mic_active(false);

    {
        let mut abort_lock = FEEDER_ABORT.lock().await;
        if let Some(handle) = abort_lock.take() {
            handle.abort();
        }
    }

    {
        let mut dec_lock = OPUS_DECODER.lock().await;
        *dec_lock = None;
    }

    JITTER_BUFFER.reset();

    {
        let mut stdin_lock = MIC_STDIN.lock().await;
        *stdin_lock = None;
    }
    {
        let mut child_lock = PACAT_CHILD.lock().await;
        if let Some(mut child) = child_lock.take() {
            let _ = child.kill();
            let _ = child.wait();
        }
    }

    // Only unload dynamic fallback modules if they were loaded dynamically by mconnect
    {
        let mut mod_lock = MIC_MODULE_IDS.lock().await;
        for mod_id in mod_lock.drain(..) {
            let _ = Command::new("pactl")
                .arg("unload-module")
                .arg(&mod_id)
                .status();
        }
    }

    // Restore physical microphone as default source and move Discord stream back to it
    if let Some(phys_mic) = get_physical_microphone() {
        let _ = Command::new("pactl").args(["set-default-source", &phys_mic]).status();
        redirect_discord_capture(&phys_mic);
    }

    let _ = Command::new("notify-send")
        .arg("-i").arg("audio-input-microphone-muted")
        .arg("MConnect Phone Microphone")
        .arg("Phone microphone stopped")
        .spawn();

    info!("Phone microphone stopped (virtual audio node preserved)");
    Ok("Phone microphone stopped".to_string())
}

pub async fn toggle_phone_mic() -> Result<String, String> {
    if IS_MIC_ACTIVE.load(Ordering::SeqCst) {
        stop_phone_mic().await
    } else {
        start_phone_mic().await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_classify_frame_wire_prefixes() {
        assert!(classify_frame(&[]).is_none());
        assert!(classify_frame(&[0x01]).is_none());
        assert!(classify_frame(&[0x00]).is_none());

        assert!(matches!(
            classify_frame(&[0x01, 0xAA, 0xBB]),
            Some(WireFrame::Opus(&[0xAA, 0xBB]))
        ));
        assert!(matches!(
            classify_frame(&[0x00, 0x11, 0x22]),
            Some(WireFrame::Pcm(&[0x11, 0x22]))
        ));
        // Legacy un-prefixed PCM that does not collide with a wire prefix.
        assert!(matches!(
            classify_frame(&[0x7F, 0x33]),
            Some(WireFrame::Pcm(&[0x7F, 0x33]))
        ));
    }

    #[test]
    fn test_vc_absence_grace_window() {
        assert!(!absence_exceeded_grace(None));
        assert!(!absence_exceeded_grace(Some(Duration::from_secs(0))));
        assert!(!absence_exceeded_grace(Some(
            VC_LEAVE_GRACE - Duration::from_millis(1)
        )));
        assert!(absence_exceeded_grace(Some(VC_LEAVE_GRACE)));
        assert!(absence_exceeded_grace(Some(
            VC_LEAVE_GRACE + Duration::from_secs(5)
        )));
    }

    #[test]
    fn test_vc_tracking_note_and_clear() {
        clear_vc_tracking();
        assert!(vc_absence_elapsed().is_none());

        note_vc_seen();
        assert!(vc_absence_elapsed().is_some());

        clear_vc_tracking();
        assert!(vc_absence_elapsed().is_none());
    }

    #[test]
    fn test_detect_discord_state() {
        let state = detect_discord_state();
        println!("Discord state: {:?}", state);
        if state.in_vc {
            assert!(state.channel_title.is_some());
        }
    }

    #[tokio::test]
    #[ignore = "requires live PipeWire"]
    async fn test_phone_mic_lifecycle() {
        let start_res = start_phone_mic().await;
        assert!(start_res.is_ok(), "start_phone_mic failed: {:?}", start_res);
        assert!(IS_MIC_ACTIVE.load(Ordering::SeqCst));

        // Verify pactl recognizes the remapped source desx_mic
        let output = std::process::Command::new("pactl").arg("list").arg("short").arg("sources").output().unwrap();
        let sources = String::from_utf8_lossy(&output.stdout);
        assert!(sources.contains("desx_mic"), "desx_mic source should exist in pactl sources: {}", sources);

        let stop_res = stop_phone_mic().await;
        assert!(stop_res.is_ok(), "stop_phone_mic failed: {:?}", stop_res);
        assert!(!IS_MIC_ACTIVE.load(Ordering::SeqCst));
    }

    #[tokio::test]
    async fn test_opus_frame_decoding_to_jitter_buffer() {
        use opus::{Application, Channels, Encoder};
        let mut encoder = Encoder::new(48000, Channels::Mono, Application::Voip).unwrap();
        let pcm_input = vec![500i16; 960];
        let mut opus_buf = vec![0u8; 1000];
        let encoded_len = encoder.encode(&pcm_input, &mut opus_buf).unwrap();

        let mut packet = vec![0x01]; // Opus prefix
        packet.extend_from_slice(&opus_buf[..encoded_len]);

        IS_MIC_ACTIVE.store(true, Ordering::SeqCst);
        {
            let mut dec_lock = OPUS_DECODER.lock().await;
            *dec_lock = opus::Decoder::new(48000, Channels::Mono).ok();
        }
        JITTER_BUFFER.reset();

        // Push 3 frames so pre-buffer threshold is reached
        for _ in 0..3 {
            write_phone_mic_chunk(&packet).await;
        }

        assert_eq!(JITTER_BUFFER.len(), 3);
        let frame = JITTER_BUFFER.pop_frame();
        assert_eq!(frame.len(), 1920);

        IS_MIC_ACTIVE.store(false, Ordering::SeqCst);
        JITTER_BUFFER.reset();
    }

    #[test]
    fn test_validate_session_id() {
        assert!(validate_session_id("vc_0").is_ok());
        assert!(validate_session_id("vc_1728871234").is_ok());
        assert!(validate_session_id("vc_12345678901234567890").is_ok());

        for bad in [
            "",
            "vc_",
            "vc_abc",
            "vc_123456789012345678901", // 21 digits
            "vc_1/../../etc",
            "../vc_1",
            "../../tmp",
            "/tmp/vc_1",
            "vc_1.opus",
            "vc_1\0",
            "vc_1 ",
            "vc_-1",
            "vc_1\\2",
            "1728871234",
        ] {
            assert!(validate_session_id(bad).is_err(), "expected rejection for {bad:?}");
        }
    }

    #[tokio::test]
    async fn test_handle_chunk_ack_rejects_traversal_negative_and_unowned() {
        let root = std::env::temp_dir().join(format!("mconnect-ack-sec-{}", uuid::Uuid::new_v4()));
        let base = root.join("recordings");
        std::fs::create_dir_all(&base).unwrap();

        // Sentinel outside base dir that traversal attempts would target
        let outside_sentinel = root.join("chunk_0000.opus");
        std::fs::write(&outside_sentinel, b"do-not-delete").unwrap();

        // Valid-looking unowned session inside base dir
        let unowned_dir = base.join("vc_999999");
        std::fs::create_dir_all(&unowned_dir).unwrap();
        let unowned_chunk = unowned_dir.join("chunk_0000.opus");
        std::fs::write(&unowned_chunk, b"unowned").unwrap();

        // Path traversal rejected
        let err = handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": "..", "chunk_index": 0 }),
        )
        .await
        .expect_err("traversal must fail");
        assert!(err.contains("Invalid 'session_id'"), "unexpected err: {err}");
        assert!(outside_sentinel.exists(), "sentinel outside base must remain");

        // Nested traversal rejected
        assert!(
            handle_chunk_ack_in_base(
                &base,
                &serde_json::json!({ "session_id": "vc_1/../../", "chunk_index": 0 }),
            )
            .await
            .is_err()
        );
        assert!(outside_sentinel.exists());

        // Negative chunk_index rejected
        assert!(
            handle_chunk_ack_in_base(
                &base,
                &serde_json::json!({ "session_id": "vc_999999", "chunk_index": -1 }),
            )
            .await
            .is_err()
        );

        // Valid-format but unowned session rejected without deletion
        let err_unowned = handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": "vc_999999", "chunk_index": 0 }),
        )
        .await
        .expect_err("unowned session must fail");
        assert!(err_unowned.contains("Unknown or already acknowledged"));
        assert!(unowned_chunk.exists(), "unowned chunk must remain");

        let _ = std::fs::remove_dir_all(&root);
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn test_handle_chunk_ack_rejects_symlinks() {
        use std::os::unix::fs::symlink;

        let root = std::env::temp_dir().join(format!("mconnect-ack-sym-{}", uuid::Uuid::new_v4()));
        let base = root.join("recordings");
        let outside = root.join("outside");
        std::fs::create_dir_all(&base).unwrap();
        std::fs::create_dir_all(&outside).unwrap();

        let outside_chunk = outside.join("chunk_0000.opus");
        std::fs::write(&outside_chunk, b"secret").unwrap();

        // Case 1: symlinked session directory pointing outside base
        let sym_session_id = "vc_1000000001";
        symlink(&outside, base.join(sym_session_id)).unwrap();
        register_owned_session(sym_session_id);
        register_owned_chunk(sym_session_id, 0);

        let err = handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": sym_session_id, "chunk_index": 0 }),
        )
        .await
        .expect_err("symlinked session dir must fail");
        assert!(err.contains("symlink"), "unexpected err: {err}");
        assert!(outside_chunk.exists(), "target file must survive symlinked dir ack");

        // Case 2: real session dir containing a symlinked chunk file pointing outside
        let file_session_id = "vc_1000000002";
        let real_dir = base.join(file_session_id);
        std::fs::create_dir_all(&real_dir).unwrap();
        symlink(&outside_chunk, real_dir.join("chunk_0000.opus")).unwrap();
        register_owned_session(file_session_id);
        register_owned_chunk(file_session_id, 0);

        let err2 = handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": file_session_id, "chunk_index": 0 }),
        )
        .await
        .expect_err("symlinked chunk file must fail");
        assert!(err2.contains("symlink"), "unexpected err: {err2}");
        assert!(outside_chunk.exists(), "target file must survive symlinked chunk ack");

        remove_owned_session_if_empty(sym_session_id);
        remove_owned_session_if_empty(file_session_id);
        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn test_handle_chunk_ack_deletes_owned_chunk_and_cleans_empty_dir() {
        let root = std::env::temp_dir().join(format!("mconnect-ack-ok-{}", uuid::Uuid::new_v4()));
        let base = root.join("recordings");
        let session_id = "vc_1728879999";
        let session_dir = base.join(session_id);
        std::fs::create_dir_all(&session_dir).unwrap();

        let chunk0 = session_dir.join("chunk_0000.opus");
        std::fs::write(&chunk0, b"opus-data").unwrap();
        register_owned_session(session_id);
        register_owned_chunk(session_id, 0);

        let ok = handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": session_id, "chunk_index": 0 }),
        )
        .await
        .expect("owned chunk ack must succeed");
        assert!(ok.contains("acknowledged and removed"));
        assert!(!chunk0.exists(), "owned chunk file must be deleted");
        assert!(!session_dir.exists(), "empty inactive session dir must be cleaned up");

        // Duplicate ack must be rejected
        let dup = handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": session_id, "chunk_index": 0 }),
        )
        .await;
        assert!(dup.is_err(), "duplicate ack must return Err");

        let _ = std::fs::remove_dir_all(&root);
    }
}

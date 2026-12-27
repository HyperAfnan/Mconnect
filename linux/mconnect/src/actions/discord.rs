#![allow(clippy::collapsible_if)]

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::ffi::OsStr;
use std::path::{Component, Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::AsyncWriteExt;
use tokio::process::{Child, ChildStdin, Command};
use tokio::sync::Mutex;
use tracing::{debug, error, info, warn};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
pub struct DiscordState {
    pub in_vc: bool,
    pub channel_title: Option<String>,
    pub is_recording: bool,
    pub is_mic_active: bool,
}

/// Owns all Discord VC recording, phone-mic jitter buffer, Opus decoder, and
/// PipeWire monitor state explicitly (no global mutable singletons).
pub struct DiscordService {
    is_recording: AtomicBool,
    is_mic_active: AtomicBool,
    record_child: Mutex<Option<Child>>,
    mic_stdin: Mutex<Option<ChildStdin>>,
    mic_module_ids: Mutex<Vec<String>>,
    previous_default_source: Mutex<Option<String>>,
    pacat_child: Mutex<Option<Child>>,
    opus_decode_errors: AtomicU64,
    jitter_buffer: Arc<JitterBuffer>,
    feeder_abort: Mutex<Option<tokio::task::AbortHandle>>,
    opus_decoder: Mutex<Option<opus::Decoder>>,
    mic_chunk_counter: AtomicU64,
    last_vc_seen_at: std::sync::Mutex<Option<Instant>>,
    pw_monitor: std::sync::Mutex<Option<Arc<super::pipewire_monitor::PipeWireMonitor>>>,
    active_session_id: Mutex<Option<String>>,
    event_tx: Mutex<Option<tokio::sync::broadcast::Sender<crate::protocol::WireMessage>>>,
    recording_sessions: std::sync::Mutex<HashMap<String, RecordingSessionState>>,
    dispatcher_task: Mutex<Option<tokio::task::JoinHandle<()>>>,
    /// Serializes recording lifecycle transitions (`start_vc_record`,
    /// `stop_vc_record_internal`, `switch_recording_stream`) so a stop can never
    /// finalize a session started after the stop began, and a switch can never
    /// interleave with a stop. Lock order: `recording_lifecycle` -> any other
    /// DiscordService mutex.
    recording_lifecycle: Mutex<()>,
}

impl Default for DiscordService {
    fn default() -> Self {
        Self::new()
    }
}

impl DiscordService {
    pub fn new() -> Self {
        Self {
            is_recording: AtomicBool::new(false),
            is_mic_active: AtomicBool::new(false),
            record_child: Mutex::new(None),
            mic_stdin: Mutex::new(None),
            mic_module_ids: Mutex::new(Vec::new()),
            previous_default_source: Mutex::new(None),
            pacat_child: Mutex::new(None),
            opus_decode_errors: AtomicU64::new(0),
            jitter_buffer: Arc::new(JitterBuffer::new(MIC_FRAME_BYTES, 3, 8)),
            feeder_abort: Mutex::new(None),
            opus_decoder: Mutex::new(opus::Decoder::new(48000, opus::Channels::Mono).ok()),
            mic_chunk_counter: AtomicU64::new(0),
            last_vc_seen_at: std::sync::Mutex::new(None),
            pw_monitor: std::sync::Mutex::new(None),
            active_session_id: Mutex::new(None),
            event_tx: Mutex::new(None),
            recording_sessions: std::sync::Mutex::new(HashMap::new()),
            dispatcher_task: Mutex::new(None),
            recording_lifecycle: Mutex::new(()),
        }
    }
}




use crate::actions::jitter_buffer::JitterBuffer;




/// 20 ms of 48 kHz mono s16le PCM.
const MIC_FRAME_BYTES: usize = 1920;
const MIC_FRAME_SAMPLES: usize = 960;

/// Concealment frame pushed when an Opus packet cannot be decoded.
static SILENCE_FRAME: [u8; MIC_FRAME_BYTES] = [0u8; MIC_FRAME_BYTES];






/// How long Discord may report "not in a VC" before capture is torn down.
/// Discord recreates its recStream on device changes, so a short absence is normal.
const VC_LEAVE_GRACE: Duration = Duration::from_secs(10);

/// Timestamp of the last poll that saw an active Discord voice channel.







fn absence_exceeded_grace(elapsed: Option<Duration>) -> bool {
    elapsed.is_some_and(|elapsed| elapsed >= VC_LEAVE_GRACE)
}








async fn extract_discord_title() -> Option<String> {
    let output = Command::new("niri").arg("msg").arg("windows").output().await.ok()?;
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

/// Server-side state for an active or pending-sync recording session.
#[derive(Debug, Clone)]
struct RecordingSessionState {
    dir: PathBuf,
    sent_chunks: HashMap<usize, String>, // chunk_index -> lowercase SHA-256 hex
    acked_chunks: HashSet<usize>,
}

/// Tracks recording sessions, their server-chosen directories, sent digests, and acked chunks.

/// JoinHandle for the background chunk dispatcher task of the active recording.

/// Resolves the private recordings base directory under `$XDG_STATE_HOME/mconnect/recordings`,
/// falling back to the private runtime directory when no state directory is available.
fn recordings_base_dir() -> PathBuf {
    if let Some(state_dir) = dirs::state_dir() {
        return state_dir.join("mconnect").join("recordings");
    }
    crate::runtime_state::resolve_secure_runtime_dir().join("recordings")
}

/// Ensures `path` exists as a real (non-symlink) directory with mode `0700` on Unix.
fn ensure_private_dir(path: &Path) -> Result<(), String> {
    if let Ok(meta) = std::fs::symlink_metadata(path) {
        if meta.file_type().is_symlink() || !meta.file_type().is_dir() {
            return Err(format!(
                "Refusing to use symlinked or non-directory path: {}",
                path.display()
            ));
        }
    }

    #[cfg(unix)]
    {
        use std::os::unix::fs::{DirBuilderExt, PermissionsExt};
        let mut builder = std::fs::DirBuilder::new();
        builder.recursive(true);
        builder.mode(0o700);
        builder
            .create(path)
            .map_err(|e| format!("Failed to create private directory {}: {e}", path.display()))?;

        let meta = std::fs::symlink_metadata(path)
            .map_err(|e| format!("Failed to inspect directory {}: {e}", path.display()))?;
        if meta.file_type().is_symlink() || !meta.file_type().is_dir() {
            return Err(format!(
                "Refusing to use symlinked or non-directory path: {}",
                path.display()
            ));
        }
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o700))
            .map_err(|e| format!("Failed to set 0700 permissions on {}: {e}", path.display()))?;
    }

    #[cfg(not(unix))]
    {
        std::fs::create_dir_all(path)
            .map_err(|e| format!("Failed to create directory {}: {e}", path.display()))?;
    }

    Ok(())
}

fn ensure_recordings_session_dir(base_dir: &Path, session_id: &str) -> Result<PathBuf, String> {
    validate_session_id(session_id)?;
    ensure_private_dir(base_dir)?;
    let session_dir = base_dir.join(session_id);
    ensure_private_dir(&session_dir)?;
    Ok(session_dir)
}

fn compute_sha256_hex(data: &[u8]) -> String {
    let digest = Sha256::digest(data);
    let mut out = String::with_capacity(digest.len() * 2);
    for b in digest {
        use std::fmt::Write;
        let _ = write!(&mut out, "{:02x}", b);
    }
    out
}

fn constant_time_eq_hex(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in ab.iter().zip(bb.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

fn generate_session_id() -> String {
    let timestamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    format!("vc_{}_{}", timestamp, uuid::Uuid::new_v4().simple())
}

/// Strict allowlist for recording session IDs (`^vc_[0-9]{1,20}_[0-9a-f]{32}$`) plus single normal path component check.
fn validate_session_id(session_id: &str) -> Result<(), String> {
    let rest = session_id
        .strip_prefix("vc_")
        .ok_or_else(|| "Invalid 'session_id' format".to_string())?;
    let (digits, uuid_hex) = rest
        .split_once('_')
        .ok_or_else(|| "Invalid 'session_id' format".to_string())?;
    if digits.is_empty() || digits.len() > 20 || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return Err("Invalid 'session_id' format".to_string());
    }
    if uuid_hex.len() != 32
        || !uuid_hex
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
    {
        return Err("Invalid 'session_id' format".to_string());
    }
    let mut components = Path::new(session_id).components();
    match (components.next(), components.next()) {
        (Some(Component::Normal(_)), None) => Ok(()),
        _ => Err("Invalid 'session_id' path component".to_string()),
    }
}

impl DiscordService {
fn register_owned_session(&self, session_id: &str, dir: PathBuf) {
    if let Ok(mut map) = self.recording_sessions.lock() {
        map.entry(session_id.to_string())
            .or_insert_with(|| RecordingSessionState {
                dir,
                sent_chunks: HashMap::new(),
                acked_chunks: HashSet::new(),
            });
    }
}

fn lookup_session_dir(&self, session_id: &str) -> Option<PathBuf> {
    self.recording_sessions
        .lock()
        .ok()
        .and_then(|map| map.get(session_id).map(|s| s.dir.clone()))
}

fn record_sent_chunk_if_unsent(&self, session_id: &str, chunk_index: usize, sha256_hex: &str) -> bool {
    if let Ok(mut map) = self.recording_sessions.lock() {
        if let Some(session) = map.get_mut(session_id) {
            if session.sent_chunks.contains_key(&chunk_index)
                || session.acked_chunks.contains(&chunk_index)
            {
                return false;
            }
            session
                .sent_chunks
                .insert(chunk_index, sha256_hex.to_string());
            return true;
        }
    }
    false
}

/// Rolls back a `record_sent_chunk_if_unsent` claim when the chunk could not be
/// delivered to any receiver, so it is offered again on the next dispatch/flush.
fn rollback_sent_chunk_claim(&self, session_id: &str, chunk_index: usize, sha256_hex: &str) {
    if let Ok(mut map) = self.recording_sessions.lock() {
        if let Some(session) = map.get_mut(session_id) {
            if session.sent_chunks.get(&chunk_index).map(String::as_str) == Some(sha256_hex) {
                session.sent_chunks.remove(&chunk_index);
            }
        }
    }
}

fn remove_owned_session_if_complete(&self, session_id: &str) {
    if let Ok(mut map) = self.recording_sessions.lock() {
        if map
            .get(session_id)
            .is_some_and(|s| s.sent_chunks.is_empty())
        {
            map.remove(session_id);
        }
    }
}
}

fn validate_contained_session_dir(base_dir: &Path, session_dir: &Path) -> Result<PathBuf, String> {
    let base_meta = std::fs::symlink_metadata(base_dir)
        .map_err(|e| format!("Recordings directory unavailable: {e}"))?;
    if base_meta.file_type().is_symlink() || !base_meta.file_type().is_dir() {
        return Err("Recordings base directory is not a regular directory".to_string());
    }

    let session_meta = std::fs::symlink_metadata(session_dir)
        .map_err(|e| format!("Session directory unavailable: {e}"))?;
    if session_meta.file_type().is_symlink() || !session_meta.file_type().is_dir() {
        return Err("Refusing to access symlinked or non-directory session path".to_string());
    }

    let canon_base = std::fs::canonicalize(base_dir)
        .map_err(|e| format!("Failed to resolve recordings directory: {e}"))?;
    let canon_session = std::fs::canonicalize(session_dir)
        .map_err(|e| format!("Failed to resolve session directory: {e}"))?;

    if canon_session.parent() != Some(canon_base.as_path()) {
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

impl DiscordService {
fn collect_unsent_chunks(&self, session_id: &str, session_dir: &Path) -> Vec<(usize, PathBuf)> {
    let Ok(entries) = std::fs::read_dir(session_dir) else {
        return Vec::new();
    };
    let (sent, acked) = self.recording_sessions
        .lock()
        .ok()
        .and_then(|map| {
            map.get(session_id)
                .map(|s| (s.sent_chunks.keys().copied().collect::<HashSet<_>>(), s.acked_chunks.clone()))
        })
        .unwrap_or_default();

    let mut chunks: Vec<(usize, PathBuf)> = entries
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter_map(|p| {
            if p.extension().is_none_or(|ext| ext != "opus") {
                return None;
            }
            let filename = p.file_name()?.to_str()?;
            let idx_str = filename.strip_prefix("chunk_")?.strip_suffix(".opus")?;
            let chunk_idx = idx_str.parse::<usize>().ok()?;
            if sent.contains(&chunk_idx) || acked.contains(&chunk_idx) {
                return None;
            }
            Some((chunk_idx, p))
        })
        .collect();
    chunks.sort_by_key(|(idx, _)| *idx);
    chunks
}
}





/// Parses `pactl list cards` to locate an ALSA card with an available analog duplex
/// (or fallback analog input) profile, avoiding any hardcoded PCI bus address.
fn find_duplex_alsa_card(pactl_cards_output: &str) -> Option<(String, String)> {
    let mut current_card: Option<String> = None;
    let mut in_profiles = false;
    let mut fallback_input: Option<(String, String)> = None;

    for line in pactl_cards_output.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with("Card #") {
            current_card = None;
            in_profiles = false;
        } else if let Some(name) = trimmed.strip_prefix("Name: ") {
            let name = name.trim();
            current_card = if name.starts_with("alsa_card.") {
                Some(name.to_string())
            } else {
                None
            };
        } else if trimmed == "Profiles:" {
            in_profiles = true;
        } else if trimmed.starts_with("Active Profile:") || trimmed.starts_with("Ports:") || trimmed.starts_with("Properties:") {
            in_profiles = false;
        } else if in_profiles {
            let Some(card) = current_card.as_deref() else {
                continue;
            };
            if trimmed.contains("available: no") {
                continue;
            }
            if let Some((profile_name, _)) = trimmed.split_once(": ") {
                let profile_name = profile_name.trim();
                if profile_name == "output:analog-stereo+input:analog-stereo" {
                    return Some((card.to_string(), profile_name.to_string()));
                }
                if fallback_input.is_none()
                    && profile_name.contains("input:analog-stereo")
                {
                    fallback_input = Some((card.to_string(), profile_name.to_string()));
                }
            }
        }
    }

    fallback_input
}

async fn get_default_source() -> Option<String> {
    Command::new("pactl")
        .arg("get-default-source")
        .output()
        .await
        .ok()
        .map(|out| String::from_utf8_lossy(&out.stdout).trim().to_string())
        .filter(|src| !src.is_empty())
}

/// Outcome of deciding whether the saved default source should be restored
/// when the phone microphone stops.
#[derive(Debug, Clone, PartialEq, Eq)]
enum DefaultSourceRestore {
    /// Write `set-default-source` back to the saved device (the current default
    /// was still `desx_mic`, or its current value could not be read).
    Restore(String),
    /// Nothing to restore: nothing was saved, or the saved value was `desx_mic`,
    /// or the saved device is already the current default.
    Nothing,
    /// The user selected a different default source while the phone mic was
    /// active; keep their newer choice instead of clobbering it.
    KeepUserChoice { saved: String, current: String },
}

/// Pure restore-decision helper for `stop_phone_mic()` / feeder-failure teardown.
/// `saved` is the source captured by `start_phone_mic()` (if any), `current` is
/// the live result of `pactl get-default-source` (`None` when unknown).
fn decide_default_source_restore(saved: Option<String>, current: Option<&str>) -> DefaultSourceRestore {
    let Some(saved) = saved else {
        return DefaultSourceRestore::Nothing;
    };
    if saved == "desx_mic" {
        return DefaultSourceRestore::Nothing;
    }
    match current {
        Some(cur) if cur == saved => DefaultSourceRestore::Nothing,
        Some(cur) if cur != "desx_mic" => DefaultSourceRestore::KeepUserChoice {
            saved,
            current: cur.to_string(),
        },
        _ => DefaultSourceRestore::Restore(saved),
    }
}

async fn ensure_audio_devices() {
    // Check if default source is missing or pointing to idle virtual sink
    if let Ok(out) = Command::new("pactl").arg("get-default-source").output().await {
        let src = String::from_utf8_lossy(&out.stdout).trim().to_string();
        if src.contains("audiorelay") || src.is_empty() {
            // Prefer an already-exposed physical ALSA microphone first
            let mut target_mic = get_physical_microphone().await;
            if target_mic.is_none() {
                // Dynamically discover an ALSA card with an available analog duplex/input profile
                if let Ok(cards_out) = Command::new("pactl").args(["list", "cards"]).output().await {
                    let cards_text = String::from_utf8_lossy(&cards_out.stdout);
                    if let Some((card, profile)) = find_duplex_alsa_card(&cards_text) {
                        info!(card = %card, profile = %profile, "Restoring ALSA card profile for physical microphone");
                        let _ = Command::new("pactl")
                            .args(["set-card-profile", &card, &profile])
                            .status()
                            .await;
                        target_mic = get_physical_microphone().await;
                    }
                }
            }
            if let Some(mic) = target_mic {
                let _ = Command::new("pactl")
                    .args(["set-default-source", &mic])
                    .status()
                    .await;
            } else {
                warn!("No physical microphone source found to restore default source");
            }
        }
    }
}

async fn stop_ffmpeg_child(mut child: Child) {
    if let Some(mut stdin) = child.stdin.take() {
        let _ = tokio::time::timeout(Duration::from_secs(1), async {
            let _ = stdin.write_all(b"q").await;
            let _ = stdin.flush().await;
        })
        .await;
    }
    if tokio::time::timeout(Duration::from_secs(5), child.wait()).await.is_err() {
        let _ = child.kill().await;
        let _ = child.wait().await;
    }
}

fn spawn_vc_ffmpeg(
    session_id: &str,
    session_dir: &Path,
    start_segment: usize,
    is_phone_mic_active: bool,
) -> Result<Child, String> {
    ensure_private_dir(session_dir)?;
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
            .kill_on_drop(true)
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
        .kill_on_drop(true)
        .spawn()
        .map_err(|e| format!("Failed to spawn ffmpeg: {}", e))
}



















fn pacat_pid_file_path() -> PathBuf {
    crate::runtime_state::resolve_secure_runtime_dir().join("mconnect-pacat.pid")
}

/// Checks `/proc/<pid>/cmdline` bytes (NUL-separated argv) to verify the process
/// is genuinely an MConnect-owned `pacat` feeder targeting `desx_mic_sink`.
fn is_owned_pacat_cmdline(cmdline: &[u8]) -> bool {
    let args: Vec<&[u8]> = cmdline
        .split(|&b| b == 0)
        .filter(|s| !s.is_empty())
        .collect();
    let Some(first) = args.first() else {
        return false;
    };
    let bin = Path::new(std::str::from_utf8(first).unwrap_or(""))
        .file_name()
        .and_then(|n| n.to_str());
    if bin != Some("pacat") {
        return false;
    }
    args[1..]
        .iter()
        .any(|arg| *arg == b"--device=desx_mic_sink")
}

async fn cleanup_stale_owned_pacat() {
    let pid_path = pacat_pid_file_path();
    let Ok(raw_pid) = std::fs::read_to_string(&pid_path) else {
        return;
    };
    let pid_str = raw_pid.trim();
    if !pid_str.is_empty() && pid_str.bytes().all(|b| b.is_ascii_digit()) {
        let cmdline_path = format!("/proc/{pid_str}/cmdline");
        if let Ok(cmdline) = std::fs::read(&cmdline_path) {
            if is_owned_pacat_cmdline(&cmdline) {
                info!(pid = %pid_str, "Cleaning up stale owned pacat feeder process");
                let _ = Command::new("kill").args(["-9", pid_str]).status().await;
            }
        }
    }
    let _ = std::fs::remove_file(&pid_path);
}

fn write_owned_pacat_pid(pid: u32) {
    let pid_path = pacat_pid_file_path();
    let mut opts = std::fs::OpenOptions::new();
    opts.write(true).create(true).truncate(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600);
    }
    if let Ok(mut f) = opts.open(&pid_path) {
        use std::io::Write;
        let _ = writeln!(f, "{pid}");
    }
}

fn remove_owned_pacat_pid() {
    let _ = std::fs::remove_file(pacat_pid_file_path());
}

/// Finds the best physical microphone source name (e.g. built-in laptop mic)
pub async fn get_physical_microphone() -> Option<String> {
    if let Ok(output) = Command::new("pactl").args(["list", "short", "sources"]).output().await {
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
pub async fn redirect_discord_capture(target_source: &str) {
    if let Ok(output) = Command::new("pactl").args(["list", "source-outputs"]).output().await {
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
                            .status()
                            .await;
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
                    .status()
                    .await;
            }
        }
    }
}

/// Checks whether the permanent virtual mic nodes already exist in PipeWire
async fn has_virtual_mic_nodes() -> bool {
    let sources = Command::new("pactl")
        .args(["list", "short", "sources"])
        .output()
        .await
        .map(|o| String::from_utf8_lossy(&o.stdout).to_string())
        .unwrap_or_default();
    let sinks = Command::new("pactl")
        .args(["list", "short", "sinks"])
        .output()
        .await
        .map(|o| String::from_utf8_lossy(&o.stdout).to_string())
        .unwrap_or_default();

    let has_source = sources.lines().any(|l| l.split_whitespace().nth(1) == Some("desx_mic"));
    let has_sink = sinks.lines().any(|l| l.split_whitespace().nth(1) == Some("desx_mic_sink"));
    has_source && has_sink
}

/// Ensures the virtual mic nodes exist, creating them dynamically only if permanent config is absent
impl DiscordService {
async fn ensure_virtual_mic(&self) -> Result<(), String> {
    if has_virtual_mic_nodes().await {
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
        .await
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
        .arg("channels=1")
        .arg("channel_map=mono")
        .output()
        .await
        .map_err(|e| format!("Failed to load remap source module: {}", e))?;

    let remap_mod_id = String::from_utf8_lossy(&remap_out.stdout).trim().to_string();
    if !remap_mod_id.chars().all(|c| c.is_ascii_digit()) || remap_mod_id.is_empty() {
        let _ = Command::new("pactl").arg("unload-module").arg(&sink_mod_id).status().await;
        warn!(output = %remap_mod_id, "Failed to load desx_mic remap source");
        return Err(format!("Failed to load remap source: {}", remap_mod_id));
    }

    let mut mod_lock = self.mic_module_ids.lock().await;
    mod_lock.clear();
    mod_lock.push(remap_mod_id);
    mod_lock.push(sink_mod_id);

    Ok(())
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

impl DiscordService {
fn push_pcm_frame(&self, pcm_data: &[u8]) {
    let count = self.mic_chunk_counter.fetch_add(1, Ordering::SeqCst);
    if count % 50 == 0 {
        let mut sum_squares = 0.0f64;
        let mut samples = 0usize;
        for c in pcm_data.chunks_exact(2) {
            let sample = i16::from_le_bytes([c[0], c[1]]) as f64;
            sum_squares += sample * sample;
            samples += 1;
        }
        let rms = if samples > 0 { (sum_squares / samples as f64).sqrt() } else { 0.0 };
        info!(chunk_num = count, bytes = pcm_data.len(), queued_chunks = self.jitter_buffer.len(), rms = format!("{:.1}", rms), "Buffered raw PCM phone mic chunk");
    }
    self.jitter_buffer.push(pcm_data);
}
}

impl DiscordService {
fn note_vc_seen(&self) {
    if let Ok(mut lock) = self.last_vc_seen_at.lock() {
        *lock = Some(Instant::now());
    }
}

fn clear_vc_tracking(&self) {
    if let Ok(mut lock) = self.last_vc_seen_at.lock() {
        *lock = None;
    }
}

fn vc_absence_elapsed(&self) -> Option<Duration> {
    self.last_vc_seen_at
        .lock()
        .ok()
        .and_then(|guard| guard.map(|at| at.elapsed()))
}

/// Registers a VC the user was already in when capture started, so leaving shortly
/// after starting (before the next metrics tick) is still detected.
async fn note_activity_started(&self) {
    if self.detect_discord_state().await.in_vc {
        self.note_vc_seen();
    }
}

pub fn set_pipewire_monitor(&self, monitor: Arc<super::pipewire_monitor::PipeWireMonitor>) {
    *self.pw_monitor.lock().unwrap() = Some(monitor);
}

/// Detects whether Discord is currently in an active voice channel and reads channel title
pub async fn detect_discord_state(&self) -> DiscordState {
    // 1. Prefer the live native pipewire-rs graph snapshot (zero subprocess spawns).
    let pw_vc = self.pw_monitor
        .lock()
        .unwrap()
        .as_ref()
        .and_then(|m| m.discord_in_vc());

    let mut in_vc = false;
    if let Some(active) = pw_vc {
        in_vc = active;
    } else if let Ok(output) = Command::new("pactl").arg("list").arg("source-outputs").output().await {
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
        extract_discord_title().await
    } else {
        None
    };

    DiscordState {
        in_vc,
        channel_title,
        is_recording: self.is_recording.load(Ordering::SeqCst),
        is_mic_active: self.is_mic_active.load(Ordering::SeqCst),
    }
}

pub async fn set_event_broadcaster(&self, tx: tokio::sync::broadcast::Sender<crate::protocol::WireMessage>) {
    let mut lock = self.event_tx.lock().await;
    *lock = Some(tx);
}

/// Broadcasts one recording chunk event. Returns `true` only when at least one
/// subscriber accepted the message; `false` when no broadcaster is registered,
/// nobody is listening, or the broadcast ring rejected the message.
async fn emit_recording_chunk_event(&self, 
    session_id: &str,
    chunk_index: usize,
    is_last: bool,
    data_b64: &str,
    sha256: Option<&str>,
) -> bool {
    let lock = self.event_tx.lock().await;
    let Some(tx) = lock.as_ref() else {
        return false;
    };
    if tx.receiver_count() == 0 {
        return false;
    }
    let mut data = serde_json::json!({
        "session_id": session_id,
        "chunk_index": chunk_index,
        "is_last": is_last,
        "data_b64": data_b64,
    });
    if let Some(digest) = sha256 {
        data["sha256"] = serde_json::Value::String(digest.to_string());
    }
    let msg = crate::protocol::WireMessage {
        msg_type: "event".to_string(),
        id: None,
        payload: Some(serde_json::json!({
            "event_type": "discord_recording_chunk",
            "data": data,
        })),
    };
    matches!(tx.send(msg), Ok(receivers) if receivers > 0)
}

/// Reads a chunk file, computes its SHA-256 digest, broadcasts it to connected
/// clients, and only keeps it marked as sent when at least one receiver accepted
/// the event. On delivery failure the claim is rolled back so the dispatcher or
/// the stop-time flush retries it.
async fn broadcast_chunk_if_unsent(&self, 
    session_id: &str,
    chunk_path: &Path,
    chunk_index: usize,
    is_last: bool,
) -> bool {
    let Ok(bytes) = std::fs::read(chunk_path) else {
        return false;
    };
    let sha256 = compute_sha256_hex(&bytes);
    // Claim the chunk before broadcasting so concurrent dispatchers/flushes never
    // send it twice and an in-flight ack can validate the digest. The claim is
    // rolled back below if delivery fails.
    if !self.record_sent_chunk_if_unsent(session_id, chunk_index, &sha256) {
        return false;
    }
    let b64 = encode_base64(&bytes);
    info!(
        chunk = chunk_index,
        is_last = is_last,
        session = %session_id,
        bytes = bytes.len(),
        "Broadcasting recording segment to phone"
    );
    if !self.emit_recording_chunk_event(session_id, chunk_index, is_last, &b64, Some(&sha256)).await {
        self.rollback_sent_chunk_claim(session_id, chunk_index, &sha256);
        warn!(
            chunk = chunk_index,
            session = %session_id,
            "Recording segment not accepted by any client; leaving it unsent for retry"
        );
        return false;
    }
    true
}

async fn switch_recording_stream(&self, is_phone_mic_active: bool) {
    // Serialize with start/stop: the stream switch takes/restarts ffmpeg and must
    // not interleave with a stop finalizing the same session.
    let _lifecycle = self.recording_lifecycle.lock().await;
    if !self.is_recording.load(Ordering::SeqCst) {
        return;
    }

    let session_id = {
        let sess_lock = self.active_session_id.lock().await;
        match sess_lock.as_ref() {
            Some(id) => id.clone(),
            None => return,
        }
    };

    let session_dir = match self.lookup_session_dir(&session_id) {
        Some(dir) => dir,
        None => return,
    };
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

    let old_child = {
        let mut lock = self.record_child.lock().await;
        lock.take()
    };
    if let Some(child) = old_child {
        stop_ffmpeg_child(child).await;
    }

    let mut lock = self.record_child.lock().await;
    match spawn_vc_ffmpeg(&session_id, &session_dir, next_chunk, is_phone_mic_active) {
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
pub async fn start_vc_record(self: &Arc<Self>, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    // Serialize the whole start against stop/switch so a racing stop can never
    // steal or finalize this session (AUDIO-05).
    let _lifecycle = self.recording_lifecycle.lock().await;
    let mut lock = self.record_child.lock().await;
    if lock.is_some() {
        return Ok("VC recording is already active".to_string());
    }

    self.note_activity_started().await;

    let session_id = generate_session_id();
    let base_dir = recordings_base_dir();
    let session_dir = ensure_recordings_session_dir(&base_dir, &session_id)?;
    self.register_owned_session(&session_id, session_dir.clone());

    {
        let mut sess_lock = self.active_session_id.lock().await;
        *sess_lock = Some(session_id.clone());
    }

    info!(session = %session_id, "Starting Discord VC 10-second segmented recording synced to phone");

    ensure_audio_devices().await;

    let is_phone_mic = self.is_mic_active.load(Ordering::SeqCst);
    let child = match spawn_vc_ffmpeg(&session_id, &session_dir, 0, is_phone_mic) {
        Ok(c) => c,
        Err(e) => {
            let mut sess_lock = self.active_session_id.lock().await;
            if sess_lock.as_deref() == Some(session_id.as_str()) {
                *sess_lock = None;
            }
            self.remove_owned_session_if_complete(&session_id);
            let _ = std::fs::remove_dir(&session_dir);
            return Err(e);
        }
    };

    *lock = Some(child);
    self.is_recording.store(true, Ordering::SeqCst);
    runtime.set_recording_active(true);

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
    let svc = Arc::clone(self);
    let dispatcher_handle = tokio::spawn(async move {
        let mut next_chunk_to_send = 0usize;
        while svc.is_recording.load(Ordering::SeqCst) {
            tokio::time::sleep(std::time::Duration::from_millis(1000)).await;
            if !svc.is_recording.load(Ordering::SeqCst) {
                break;
            }
            let next_target = session_dir_clone.join(format!("chunk_{:04}.opus", next_chunk_to_send + 1));
            // When chunk N+1 appears, chunk N is closed and complete
            if next_target.exists() {
                let current_chunk = session_dir_clone.join(format!("chunk_{:04}.opus", next_chunk_to_send));
                if current_chunk.exists() {
                    if svc.broadcast_chunk_if_unsent(
                        &session_id_clone,
                        &current_chunk,
                        next_chunk_to_send,
                        false,
                    )
                    .await
                    {
                        next_chunk_to_send += 1;
                    }
                }
            }
        }
    });
    {
        let mut task_lock = self.dispatcher_task.lock().await;
        if let Some(prev) = task_lock.take() {
            prev.abort();
        }
        *task_lock = Some(dispatcher_handle);
    }

    Ok(format!("Started segmented VC recording (session {})", session_id))
}

/// Stops active VC recording cleanly and notifies user
pub async fn stop_vc_record(&self, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    self.stop_vc_record_internal(true, runtime).await
}

/// Stops VC recording. With `sync_to_phone = false` the remaining segments are
/// kept on the desktop instead of being broadcast to a client that is gone.
async fn stop_vc_record_internal(&self, sync_to_phone: bool, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    // Serialize the stop with start/switch. The session to finalize is captured
    // before any await so a session started afterwards can never be stolen.
    let _lifecycle = self.recording_lifecycle.lock().await;
    let captured_session_id = {
        let sess_lock = self.active_session_id.lock().await;
        sess_lock.clone()
    };
    let child = {
        let mut lock = self.record_child.lock().await;
        lock.take()
    };
    let child = match child {
        Some(c) => c,
        None => return Ok("No active recording to stop".to_string()),
    };

    self.is_recording.store(false, Ordering::SeqCst);
    runtime.set_recording_active(false);

    // Finalize ffmpeg gracefully without holding self.record_child across waits
    stop_ffmpeg_child(child).await;

    // Wait for the background dispatcher to exit before scanning/finalizing chunks
    // so the same chunk cannot be broadcast concurrently during shutdown.
    let dispatcher_handle = {
        let mut task_lock = self.dispatcher_task.lock().await;
        task_lock.take()
    };
    if let Some(handle) = dispatcher_handle {
        let abort_handle = handle.abort_handle();
        if tokio::time::timeout(Duration::from_secs(2), handle).await.is_err() {
            abort_handle.abort();
        }
    }

    // Clear active_session_id only when it still points at the session we
    // captured at the start of this stop; any newer session is left untouched.
    {
        let mut sess_lock = self.active_session_id.lock().await;
        if sess_lock.as_deref() == captured_session_id.as_deref() {
            *sess_lock = None;
        } else if let Some(current) = sess_lock.as_deref() {
            warn!(
                finalized_session = ?captured_session_id,
                active_session = %current,
                "Active recording session changed during stop; leaving newer session active"
            );
        }
    }

    let session_id = captured_session_id;
    let kept_dir = session_id.as_deref().and_then(|id| self.lookup_session_dir(id));

    if sync_to_phone {
        if let Some(session_id) = session_id {
            if let Some(session_dir) = self.lookup_session_dir(&session_id) {
                let unsent = self.collect_unsent_chunks(&session_id, &session_dir);
                if !unsent.is_empty() {
                    let last_pos = unsent.len() - 1;
                    for (pos, (chunk_idx, file)) in unsent.into_iter().enumerate() {
                        let is_last = pos == last_pos;
                        self.broadcast_chunk_if_unsent(&session_id, &file, chunk_idx, is_last).await;
                    }
                } else {
                    // All chunk files were already sent by the dispatcher; emit a lightweight
                    // completion marker so Android still runs OggOpusStitcher.
                    let last_sent_idx = self.recording_sessions
                        .lock()
                        .ok()
                        .and_then(|map| {
                            map.get(&session_id).and_then(|s| {
                                s.sent_chunks
                                    .keys()
                                    .chain(s.acked_chunks.iter())
                                    .copied()
                                    .max()
                            })
                        });
                    if let Some(last_idx) = last_sent_idx {
                        info!(session = %session_id, last_chunk = last_idx, "All recording chunks already sent; broadcasting finalization marker");
                        self.emit_recording_chunk_event(&session_id, last_idx, true, "", None).await;
                    } else {
                        self.remove_owned_session_if_complete(&session_id);
                    }
                }
            }
        }
    }

    let (notif_body, result) = if sync_to_phone {
        (
            "Recording finalized and uploaded to phone".to_string(),
            "Recording stopped and synced to phone",
        )
    } else {
        let dir_label = kept_dir
            .map(|p| p.display().to_string())
            .unwrap_or_else(|| recordings_base_dir().display().to_string());
        (
            format!("Recording stopped (phone disconnected) — segments kept in {dir_label}"),
            "Recording stopped; segments kept on desktop",
        )
    };

    let _ = Command::new("notify-send")
        .arg("-i").arg("document-save")
        .arg("MConnect Call Recording")
        .arg(&notif_body)
        .spawn();

    info!(synced_to_phone = sync_to_phone, "Discord VC recording finalized");
    Ok(result.to_string())
}

/// Single reconciliation entry point: stops the phone microphone and/or VC
/// recording once Discord has reported "not in a VC" for longer than
/// [`VC_LEAVE_GRACE`]. Returns true when something was actually torn down.
pub async fn reconcile_state(&self, in_vc: bool, runtime: &crate::runtime_state::RuntimeState) -> bool {
    if in_vc {
        self.note_vc_seen();
        return false;
    }

    if !absence_exceeded_grace(self.vc_absence_elapsed()) {
        return false;
    }

    let recording = self.is_recording.load(Ordering::SeqCst);
    let mic_active = self.is_mic_active.load(Ordering::SeqCst);
    if !recording && !mic_active {
        self.clear_vc_tracking();
        return false;
    }

    warn!(
        recording = recording,
        mic_active = mic_active,
        grace_secs = VC_LEAVE_GRACE.as_secs(),
        "Discord VC absent past grace period; reconciling capture state"
    );

    if recording {
        if let Err(err) = self.stop_vc_record_internal(true, runtime).await {
            warn!(error = %err, "Failed to stop VC recording during reconciliation");
        }
    }
    if mic_active {
        if let Err(err) = self.stop_phone_mic(runtime).await {
            warn!(error = %err, "Failed to stop phone mic during reconciliation");
        }
    }

    self.clear_vc_tracking();
    true
}

/// Everything that depends on a connected phone (recordings are streamed to it,
/// the mic is fed by it) is torn down when the client goes away.
pub async fn reconcile_client_disconnect(&self, runtime: &crate::runtime_state::RuntimeState) {
    if self.is_recording.load(Ordering::SeqCst) {
        if let Err(err) = self.stop_vc_record_internal(false, runtime).await {
            warn!(error = %err, "Failed to stop VC recording after client disconnect");
        }
    }
    if self.is_mic_active.load(Ordering::SeqCst) {
        if let Err(err) = self.stop_phone_mic(runtime).await {
            warn!(error = %err, "Failed to stop phone mic after client disconnect");
        }
    }
    self.clear_vc_tracking();
}

/// Graceful daemon shutdown (SIGINT/SIGTERM): finalize any active recording
/// without trying to sync to a departing client (segments stay on desktop),
/// then stop the phone microphone so the previous default source is restored
/// and the `pacat` child / PID file are cleaned up. `stop_phone_mic` is gated on
/// active state or a saved default source, so calling it unconditionally is
/// idempotent and also recovers a saved source left by a failed start.
pub async fn shutdown(&self, runtime: &crate::runtime_state::RuntimeState) {
    if self.is_recording.load(Ordering::SeqCst) {
        if let Err(err) = self.stop_vc_record_internal(false, runtime).await {
            warn!(error = %err, "Failed to stop VC recording during daemon shutdown");
        }
    }
    if let Err(err) = self.stop_phone_mic(runtime).await {
        warn!(error = %err, "Failed to stop phone mic during daemon shutdown");
    }
    self.clear_vc_tracking();
    info!("Discord capture state finalized for daemon shutdown");
}

pub async fn handle_chunk_ack(&self, params: &serde_json::Value) -> Result<String, String> {
    self.handle_chunk_ack_in_base(&recordings_base_dir(), params).await
}

async fn handle_chunk_ack_in_base(&self, 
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

    let provided_sha = params
        .get("sha256")
        .or_else(|| params.get("params").and_then(|p| p.get("sha256")))
        .and_then(|v| v.as_str())
        .map(|s| s.to_ascii_lowercase())
        .ok_or_else(|| "Missing 'sha256' parameter".to_string())?;
    if provided_sha.len() != 64
        || !provided_sha
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
    {
        return Err("Invalid 'sha256' parameter".to_string());
    }

    // Look up the server-recorded session directory and expected chunk digest;
    // never construct deletion paths from the raw wire session_id.
    let session_dir = {
        let map = self.recording_sessions
            .lock()
            .map_err(|_| "Recording session registry unavailable".to_string())?;
        let session = map.get(session_id).ok_or_else(|| {
            format!("Unknown session {}", session_id)
        })?;
        if session.acked_chunks.contains(&chunk_index) {
            return Err(format!(
                "Chunk {} for session {} already acknowledged",
                chunk_index, session_id
            ));
        }
        let expected_sha = session.sent_chunks.get(&chunk_index).ok_or_else(|| {
            format!(
                "Unknown chunk {} for session {}",
                chunk_index, session_id
            )
        })?;
        if !constant_time_eq_hex(expected_sha, &provided_sha) {
            return Err(format!(
                "SHA-256 mismatch for chunk {} of session {}",
                chunk_index, session_id
            ));
        }
        session.dir.clone()
    };

    let canon_session = validate_contained_session_dir(base_dir, &session_dir)?;
    if let Some(chunk_path) = validate_contained_chunk_path(&canon_session, chunk_index)? {
        match std::fs::remove_file(&chunk_path) {
            Ok(()) => {
                info!(session = %session_id, chunk = chunk_index, "Phone acknowledged chunk (SHA-256 verified): deleted temporary file from desktop");
            }
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(e) => return Err(format!("Failed to remove chunk file: {e}")),
        }
    }

    if let Ok(mut map) = self.recording_sessions.lock() {
        if let Some(session) = map.get_mut(session_id) {
            session.sent_chunks.remove(&chunk_index);
            session.acked_chunks.insert(chunk_index);
        }
    }

    let is_active_session = {
        let sess_lock = self.active_session_id.lock().await;
        sess_lock.as_deref() == Some(session_id)
    };

    if !is_active_session {
        let verified_dir = validate_contained_session_dir(base_dir, &session_dir)?;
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
        self.remove_owned_session_if_complete(session_id);
    }

    Ok(format!("Chunk {} for session {} acknowledged and removed", chunk_index, session_id))
}

pub async fn toggle_vc_record(self: &Arc<Self>, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    if self.is_recording.load(Ordering::SeqCst) {
        self.stop_vc_record(runtime).await
    } else {
        self.start_vc_record(runtime).await
    }
}

/// Sets up PipeWire virtual microphone sink, remaps to true source, and launches pacat feeder
pub async fn start_phone_mic(self: &Arc<Self>, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    let mut stdin_lock = self.mic_stdin.lock().await;
    if stdin_lock.is_some() {
        return Ok("Phone microphone is already active".to_string());
    }

    self.note_activity_started().await;

    // 0. Clean up any stale owned pacat feeder process recorded in our PID file
    cleanup_stale_owned_pacat().await;

    // 1. Ensure virtual microphone exists (prefers static PipeWire node)
    self.ensure_virtual_mic().await?;

    // 2. Save the current default source and switch to 'desx_mic'
    if let Some(prev_source) = get_default_source().await {
        if prev_source != "desx_mic" {
            let mut saved = self.previous_default_source.lock().await;
            if saved.is_none() {
                *saved = Some(prev_source);
            }
        }
    }
    let _ = Command::new("pactl")
        .arg("set-default-source")
        .arg("desx_mic")
        .status()
        .await;

    // 3. Normalize volume to 100% and ensure unmuted on both sink and source
    let _ = Command::new("pactl").args(["set-sink-volume", "desx_mic_sink", "100%"]).status().await;
    let _ = Command::new("pactl").args(["set-source-volume", "desx_mic", "100%"]).status().await;
    let _ = Command::new("pactl").args(["set-sink-mute", "desx_mic_sink", "0"]).status().await;
    let _ = Command::new("pactl").args(["set-source-mute", "desx_mic", "0"]).status().await;

    // 4. Actively redirect Discord voice capture stream to desx_mic
    redirect_discord_capture("desx_mic").await;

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
        .kill_on_drop(true)
        .spawn()
        .map_err(|e| format!("Failed to spawn pacat: {}", e))?;

    if let Some(pid) = child.id() {
        write_owned_pacat_pid(pid);
    }

    if let Some(stdin) = child.stdin.take() {
        *stdin_lock = Some(stdin);
        drop(stdin_lock);
        {
            let mut pacat_lock = self.pacat_child.lock().await;
            *pacat_lock = Some(child);
        }
        self.is_mic_active.store(true, Ordering::SeqCst);
        runtime.set_mic_active(true);
        self.mic_chunk_counter.store(0, Ordering::SeqCst);

        // Reset jitter buffer and reinitialize Opus decoder
        self.jitter_buffer.reset();
        {
            let mut dec_lock = self.opus_decoder.lock().await;
            *dec_lock = opus::Decoder::new(48000, opus::Channels::Mono).ok();
        }

        // Spawn high-cadence feeder task running at exact 20ms interval with bounded async writes
        let feeder_jb = Arc::clone(&self.jitter_buffer);
        let svc = Arc::clone(self);
        let feeder_runtime = runtime.clone();
        let feeder_task = tokio::spawn(async move {
            let mut interval = tokio::time::interval(std::time::Duration::from_millis(20));
            interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

            while svc.is_mic_active.load(Ordering::SeqCst) {
                interval.tick().await;
                let frame = feeder_jb.pop_frame();
                let mut stdin = {
                    let mut lock = svc.mic_stdin.lock().await;
                    match lock.take() {
                        Some(s) => s,
                        None => break,
                    }
                };
                let write_res = tokio::time::timeout(Duration::from_millis(50), async {
                    stdin.write_all(&frame).await?;
                    stdin.flush().await
                })
                .await;
                match write_res {
                    Ok(Ok(())) => {
                        if !svc.is_mic_active.load(Ordering::SeqCst) {
                            break;
                        }
                        let mut lock = svc.mic_stdin.lock().await;
                        if lock.is_none() {
                            *lock = Some(stdin);
                        } else {
                            break;
                        }
                    }
                    Err(_elapsed) => {
                        // Recoverable backpressure: pacat/PipeWire is momentarily
                        // stalled. Drop this frame, keep the pipe and active state,
                        // and continue on the next 20 ms tick (AUDIO-03).
                        debug!(
                            queued_chunks = feeder_jb.len(),
                            "Phone mic stdin write timed out (backpressure); dropping frame and keeping capture active"
                        );
                        let mut lock = svc.mic_stdin.lock().await;
                        if lock.is_none() {
                            *lock = Some(stdin);
                        } else {
                            break;
                        }
                    }
                    Ok(Err(err)) => {
                        // Hard pipe error (EPIPE, closed descriptor, ...): the
                        // feeder cannot recover. Drop stdin and tear down the
                        // capture state, reap pacat, remove the PID file and
                        // surface the error, then exit this task (AUDIO-03).
                        error!(error = %err, "Phone mic feeder write failed; tearing down capture");
                        drop(stdin);
                        svc.handle_feeder_write_failure(&feeder_runtime, &err.to_string()).await;
                        break;
                    }
                }
            }
        });

        {
            let mut abort_lock = self.feeder_abort.lock().await;
            *abort_lock = Some(feeder_task.abort_handle());
        }

        let _ = Command::new("notify-send")
            .arg("-i").arg("audio-input-microphone")
            .arg("MConnect Phone Microphone")
            .arg("Phone is now streaming microphone input to desktop")
            .spawn();

        info!("Phone microphone active and feeding into desx_mic via desx_mic_sink (jitter buffer + opus decoder active)");
        self.switch_recording_stream(true).await;
        Ok("Phone microphone activated".to_string())
    } else {
        let _ = child.kill().await;
        let _ = child.wait().await;
        remove_owned_pacat_pid();
        Err("Failed to open pacat stdin".to_string())
    }
}

async fn decode_opus_frame(&self, opus_data: &[u8]) {
    let mut pcm_out = vec![0i16; MIC_FRAME_SAMPLES];

    let decoded = {
        let mut dec_lock = self.opus_decoder.lock().await;
        dec_lock
            .as_mut()
            .and_then(|decoder| decoder.decode(opus_data, &mut pcm_out, false).ok())
    };

    let Some(samples) = decoded else {
        // Never reinterpret the compressed payload as PCM: that produced a
        // full-scale noise burst on a single corrupt frame.
        let errors = self.opus_decode_errors.fetch_add(1, Ordering::SeqCst) + 1;
        if errors == 1 || errors % 100 == 0 {
            warn!(
                errors = errors,
                bytes = opus_data.len(),
                "Dropping undecodable Opus frame; inserting concealment silence"
            );
        }
        self.jitter_buffer.push(&SILENCE_FRAME);
        return;
    };

    let mut byte_buf = Vec::with_capacity(samples * 2);
    for s in &pcm_out[..samples] {
        byte_buf.extend_from_slice(&s.to_le_bytes());
    }

    let count = self.mic_chunk_counter.fetch_add(1, Ordering::SeqCst);
    if count % 50 == 0 {
        let mut sum_squares = 0.0f64;
        for &sample in &pcm_out[..samples] {
            let val = sample as f64;
            sum_squares += val * val;
        }
        let rms = if samples > 0 { (sum_squares / samples as f64).sqrt() } else { 0.0 };
        info!(chunk_num = count, opus_bytes = opus_data.len(), pcm_samples = samples, queued_chunks = self.jitter_buffer.len(), rms = format!("{:.1}", rms), "Decoded Opus phone mic frame");
    }
    self.jitter_buffer.push(&byte_buf);
}

/// Writes an incoming binary audio frame (Opus-compressed or raw PCM) to the
/// adaptive jitter buffer.
pub async fn write_phone_mic_chunk(&self, chunk: &[u8]) {
    if !self.is_mic_active.load(Ordering::SeqCst) {
        return;
    }

    match classify_frame(chunk) {
        None => {}
        Some(WireFrame::Opus(opus_data)) => self.decode_opus_frame(opus_data).await,
        Some(WireFrame::Pcm(pcm_data)) => self.push_pcm_frame(pcm_data),
    }
}

/// Feeder hard-error teardown: clear active state, abort/stop the feeder, reap
/// pacat, drop stdin, remove the owned PID file, restore the saved default sound
/// source and surface the failure. Runs inside the feeder task itself, so the
/// task exits by breaking its loop rather than aborting itself mid-cleanup.
async fn handle_feeder_write_failure(
    &self,
    runtime: &crate::runtime_state::RuntimeState,
    reason: &str,
) {
    self.is_mic_active.store(false, Ordering::SeqCst);
    runtime.set_mic_active(false);

    {
        let mut abort_lock = self.feeder_abort.lock().await;
        *abort_lock = None;
    }
    {
        let mut dec_lock = self.opus_decoder.lock().await;
        *dec_lock = None;
    }
    self.jitter_buffer.reset();
    {
        let mut stdin_lock = self.mic_stdin.lock().await;
        *stdin_lock = None;
    }
    let child = {
        let mut child_lock = self.pacat_child.lock().await;
        child_lock.take()
    };
    if let Some(mut child) = child {
        let _ = child.kill().await;
        let _ = child.wait().await;
    }
    remove_owned_pacat_pid();
    let restored = self.restore_default_source_after_mic_stop().await;

    let _ = Command::new("notify-send")
        .arg("-i").arg("dialog-error")
        .arg("MConnect Phone Microphone")
        .arg(format!("Phone microphone stopped: {reason}"))
        .spawn();

    error!(
        reason = %reason,
        restored_source = ?restored,
        "Phone microphone capture torn down after feeder write error"
    );
}

/// Restores the default source captured by `start_phone_mic()` when the phone
/// mic stops, without guessing a physical microphone and without overwriting a
/// newer default source the user picked while the mic was active.
async fn restore_default_source_after_mic_stop(&self) -> Option<String> {
    let saved_source = {
        let mut saved = self.previous_default_source.lock().await;
        saved.take()
    };
    let Some(saved_source) = saved_source else {
        info!("No previous audio default source recorded for this phone mic session; leaving default source unchanged");
        return None;
    };
    if saved_source == "desx_mic" {
        info!("Saved default source was desx_mic; nothing to restore after phone mic stop");
        return None;
    }
    let current = get_default_source().await;
    match decide_default_source_restore(Some(saved_source), current.as_deref()) {
        DefaultSourceRestore::Restore(source) => {
            let ok = Command::new("pactl")
                .args(["set-default-source", &source])
                .status()
                .await
                .map(|status| status.success())
                .unwrap_or(false);
            if ok {
                redirect_discord_capture(&source).await;
                info!(source = %source, "Restored previous audio default source after phone mic stop");
                Some(source)
            } else {
                warn!(source = %source, "Failed to restore previous audio default source after phone mic stop; keeping it for a later retry");
                let mut saved = self.previous_default_source.lock().await;
                *saved = Some(source);
                None
            }
        }
        DefaultSourceRestore::Nothing => {
            info!("Audio default source already matches the saved device; nothing to restore");
            None
        }
        DefaultSourceRestore::KeepUserChoice { saved, current } => {
            info!(
                saved = %saved,
                current = %current,
                "Default audio source changed while the phone mic was active; keeping the user's newer choice"
            );
            None
        }
    }
}

/// Stops phone microphone and cleans up PipeWire modules. Idempotent and gated
/// on actual capture state: when the mic is not active and no default source was
/// saved by a previous start, this returns immediately without running `pactl`
/// or touching Discord's capture stream (AUDIO-01).
pub async fn stop_phone_mic(&self, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    let mic_active = self.is_mic_active.load(Ordering::SeqCst);
    let has_saved_source = {
        let saved = self.previous_default_source.lock().await;
        saved.is_some()
    };
    if !mic_active && !has_saved_source {
        debug!("stop_phone_mic ignored: phone microphone is not active and no default source is saved");
        return Ok("Phone microphone is not active".to_string());
    }

    self.switch_recording_stream(false).await;
    self.is_mic_active.store(false, Ordering::SeqCst);
    runtime.set_mic_active(false);

    {
        let mut abort_lock = self.feeder_abort.lock().await;
        if let Some(handle) = abort_lock.take() {
            handle.abort();
        }
    }

    {
        let mut dec_lock = self.opus_decoder.lock().await;
        *dec_lock = None;
    }

    self.jitter_buffer.reset();

    {
        let mut stdin_lock = self.mic_stdin.lock().await;
        *stdin_lock = None;
    }
    let child = {
        let mut child_lock = self.pacat_child.lock().await;
        child_lock.take()
    };
    if let Some(mut child) = child {
        let _ = child.kill().await;
        let _ = child.wait().await;
    }
    remove_owned_pacat_pid();

    // Only unload dynamic fallback modules if they were loaded dynamically by mconnect
    let mod_ids: Vec<String> = {
        let mut mod_lock = self.mic_module_ids.lock().await;
        mod_lock.drain(..).collect()
    };
    for mod_id in mod_ids {
        let _ = Command::new("pactl")
            .arg("unload-module")
            .arg(&mod_id)
            .status()
            .await;
    }

    // Restore the default source that was active before the phone mic started.
    // Only a source actually captured by start_phone_mic is restored; there is
    // no guessing fallback to the first physical microphone.
    self.restore_default_source_after_mic_stop().await;

    let _ = Command::new("notify-send")
        .arg("-i").arg("audio-input-microphone-muted")
        .arg("MConnect Phone Microphone")
        .arg("Phone microphone stopped")
        .spawn();

    info!("Phone microphone stopped (virtual audio node preserved)");
    Ok("Phone microphone stopped".to_string())
}

pub async fn toggle_phone_mic(self: &Arc<Self>, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    if self.is_mic_active.load(Ordering::SeqCst) {
        self.stop_phone_mic(runtime).await
    } else {
        self.start_phone_mic(runtime).await
    }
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
        let svc = DiscordService::new();
        svc.clear_vc_tracking();
        assert!(svc.vc_absence_elapsed().is_none());

        svc.note_vc_seen();
        assert!(svc.vc_absence_elapsed().is_some());

        svc.clear_vc_tracking();
        assert!(svc.vc_absence_elapsed().is_none());
    }

    #[tokio::test]
    async fn test_detect_discord_state() {
        let svc = DiscordService::new();
        let state = svc.detect_discord_state().await;
        println!("Discord state: {:?}", state);
        if state.in_vc {
            assert!(state.channel_title.is_some());
        }
    }

    #[test]
    fn test_find_duplex_alsa_card() {
        let sample = r#"
Card #40
	Name: bluez_card.AA_BB_CC_DD_EE_FF
	Profiles:
		output:analog-stereo+input:analog-stereo: Duplex (sinks: 1, sources: 1, priority: 100, available: yes)

Card #42
	Name: alsa_card.pci-0000_05_00.6
	Profiles:
		off: Off (sinks: 0, sources: 0, priority: 0, available: yes)
		output:analog-stereo: Analog Stereo Output (sinks: 1, sources: 0, priority: 6500, available: yes)
		output:analog-stereo+input:analog-stereo: Analog Stereo Duplex (sinks: 1, sources: 1, priority: 6565, available: no)
		output:hdmi-stereo+input:analog-stereo: HDMI + Analog Input (sinks: 1, sources: 1, priority: 5000, available: yes)
"#;
        assert_eq!(
            find_duplex_alsa_card(sample),
            Some((
                "alsa_card.pci-0000_05_00.6".to_string(),
                "output:hdmi-stereo+input:analog-stereo".to_string()
            ))
        );

        let full_duplex = r#"
Card #43
	Name: alsa_card.usb-Focusrite_Scarlett
	Profiles:
		output:analog-stereo+input:analog-stereo: Analog Stereo Duplex (available: yes)
"#;
        assert_eq!(
            find_duplex_alsa_card(full_duplex),
            Some((
                "alsa_card.usb-Focusrite_Scarlett".to_string(),
                "output:analog-stereo+input:analog-stereo".to_string()
            ))
        );

        assert_eq!(find_duplex_alsa_card("Card #1\n\tName: bluez_card.x\n"), None);
    }

    #[test]
    fn test_is_owned_pacat_cmdline() {
        assert!(is_owned_pacat_cmdline(
            b"/usr/bin/pacat\0--playback\0--device=desx_mic_sink\0--rate=48000\0"
        ));
        assert!(is_owned_pacat_cmdline(b"pacat\0--device=desx_mic_sink\0"));
        assert!(!is_owned_pacat_cmdline(b"/bin/bash\0-c\0echo pacat --device=desx_mic_sink\0"));
        assert!(!is_owned_pacat_cmdline(b"/usr/bin/pacat\0--device=other_sink\0"));
        assert!(!is_owned_pacat_cmdline(b""));
    }

    #[tokio::test]
    #[ignore = "requires live PipeWire"]
    async fn test_phone_mic_lifecycle() {
        let svc = Arc::new(DiscordService::new());
        let rt = crate::runtime_state::RuntimeState::new();
        let start_res = svc.start_phone_mic(&rt).await;
        assert!(start_res.is_ok(), "start_phone_mic failed: {:?}", start_res);
        assert!(svc.is_mic_active.load(Ordering::SeqCst));

        // Verify pactl recognizes the remapped source desx_mic
        let output = std::process::Command::new("pactl").arg("list").arg("short").arg("sources").output().unwrap();
        let sources = String::from_utf8_lossy(&output.stdout);
        assert!(sources.contains("desx_mic"), "desx_mic source should exist in pactl sources: {}", sources);

        let stop_res = svc.stop_phone_mic(&rt).await;
        assert!(stop_res.is_ok(), "stop_phone_mic failed: {:?}", stop_res);
        assert!(!svc.is_mic_active.load(Ordering::SeqCst));
    }

    #[tokio::test]
    async fn test_opus_frame_decoding_to_jitter_buffer() {
        use opus::{Application, Channels, Encoder};
        let svc = DiscordService::new();
        let mut encoder = Encoder::new(48000, Channels::Mono, Application::Voip).unwrap();
        let pcm_input = vec![500i16; 960];
        let mut opus_buf = vec![0u8; 1000];
        let encoded_len = encoder.encode(&pcm_input, &mut opus_buf).unwrap();

        let mut packet = vec![0x01]; // Opus prefix
        packet.extend_from_slice(&opus_buf[..encoded_len]);

        svc.is_mic_active.store(true, Ordering::SeqCst);
        {
            let mut dec_lock = svc.opus_decoder.lock().await;
            *dec_lock = opus::Decoder::new(48000, Channels::Mono).ok();
        }
        svc.jitter_buffer.reset();

        // Push 3 frames so pre-buffer threshold is reached
        for _ in 0..3 {
            svc.write_phone_mic_chunk(&packet).await;
        }

        assert_eq!(svc.jitter_buffer.len(), 3);
        let frame = svc.jitter_buffer.pop_frame();
        assert_eq!(frame.len(), 1920);

        svc.is_mic_active.store(false, Ordering::SeqCst);
        svc.jitter_buffer.reset();
    }

    #[test]
    fn test_validate_session_id() {
        let uuid_a = "0123456789abcdef0123456789abcdef";
        assert!(validate_session_id(&format!("vc_0_{uuid_a}")).is_ok());
        assert!(validate_session_id(&format!("vc_1728871234_{uuid_a}")).is_ok());
        assert!(validate_session_id(&format!("vc_12345678901234567890_{uuid_a}")).is_ok());

        for bad in [
            "",
            "vc_",
            "vc_abc",
            "vc_1728871234", // legacy 1s timestamp-only ID without UUID
            "vc_1728871234_0123456789ABCDEF0123456789ABCDEF", // uppercase hex
            "vc_1728871234_0123456789abcdef", // too short
            "vc_123456789012345678901_0123456789abcdef0123456789abcdef", // 21 digits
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

    #[test]
    fn test_generate_session_id_is_unique_and_valid() {
        let id1 = generate_session_id();
        let id2 = generate_session_id();
        assert_ne!(id1, id2, "consecutive session IDs must not collide");
        assert!(validate_session_id(&id1).is_ok(), "invalid generated id1: {id1}");
        assert!(validate_session_id(&id2).is_ok(), "invalid generated id2: {id2}");
    }

    #[cfg(unix)]
    #[test]
    fn test_ensure_private_dir_sets_0700_and_rejects_symlink() {
        use std::os::unix::fs::{symlink, PermissionsExt};

        let root = std::env::temp_dir().join(format!("mconnect-privdir-{}", uuid::Uuid::new_v4()));
        let base = root.join("mconnect").join("recordings");
        let session_id = generate_session_id();
        let session_dir = ensure_recordings_session_dir(&base, &session_id).unwrap();

        let base_mode = std::fs::metadata(&base).unwrap().permissions().mode() & 0o777;
        let sess_mode = std::fs::metadata(&session_dir).unwrap().permissions().mode() & 0o777;
        assert_eq!(base_mode, 0o700, "recordings base dir must be 0700");
        assert_eq!(sess_mode, 0o700, "session dir must be 0700");

        // Widen permissions manually and ensure ensure_private_dir tightens back to 0700
        std::fs::set_permissions(&session_dir, std::fs::Permissions::from_mode(0o755)).unwrap();
        ensure_private_dir(&session_dir).unwrap();
        let fixed_mode = std::fs::metadata(&session_dir).unwrap().permissions().mode() & 0o777;
        assert_eq!(fixed_mode, 0o700, "ensure_private_dir must restore 0700");

        // Symlink must be rejected
        let link = root.join("link_dir");
        symlink(&session_dir, &link).unwrap();
        assert!(ensure_private_dir(&link).is_err(), "symlink path must be rejected");

        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn test_collect_unsent_chunks_skips_sent_and_sorts_numerically() {
        let svc = DiscordService::new();
        let root = std::env::temp_dir().join(format!("mconnect-unsent-{}", uuid::Uuid::new_v4()));
        let session_id = generate_session_id();
        let session_dir = root.join(&session_id);
        std::fs::create_dir_all(&session_dir).unwrap();

        for idx in [0usize, 1, 2, 9, 10] {
            std::fs::write(session_dir.join(format!("chunk_{idx:04}.opus")), b"data").unwrap();
        }
        svc.register_owned_session(&session_id, session_dir.clone());
        let sha = compute_sha256_hex(b"data");
        assert!(svc.record_sent_chunk_if_unsent(&session_id, 0, &sha));
        assert!(!svc.record_sent_chunk_if_unsent(&session_id, 0, &sha));
        assert!(svc.record_sent_chunk_if_unsent(&session_id, 1, &sha));

        let unsent = svc.collect_unsent_chunks(&session_id, &session_dir);
        let idxs: Vec<usize> = unsent.into_iter().map(|(i, _)| i).collect();
        assert_eq!(idxs, vec![2, 9, 10]);

        if let Ok(mut map) = svc.recording_sessions.lock() {
            map.remove(&session_id);
        }
        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn test_handle_chunk_ack_rejects_traversal_negative_and_unowned() {
        let svc = DiscordService::new();
        let root = std::env::temp_dir().join(format!("mconnect-ack-sec-{}", uuid::Uuid::new_v4()));
        let base = root.join("recordings");
        std::fs::create_dir_all(&base).unwrap();

        // Sentinel outside base dir that traversal attempts would target
        let outside_sentinel = root.join("chunk_0000.opus");
        std::fs::write(&outside_sentinel, b"do-not-delete").unwrap();

        // Valid-looking unowned session inside base dir
        let unowned_id = "vc_999999_0123456789abcdef0123456789abcdef";
        let unowned_dir = base.join(unowned_id);
        std::fs::create_dir_all(&unowned_dir).unwrap();
        let unowned_chunk = unowned_dir.join("chunk_0000.opus");
        std::fs::write(&unowned_chunk, b"unowned").unwrap();
        let dummy_sha = compute_sha256_hex(b"unowned");

        // Path traversal rejected
        let err = svc.handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": "..", "chunk_index": 0, "sha256": dummy_sha }),
        )
        .await
        .expect_err("traversal must fail");
        assert!(err.contains("Invalid 'session_id'"), "unexpected err: {err}");
        assert!(outside_sentinel.exists(), "sentinel outside base must remain");

        // Nested traversal rejected
        assert!(
            svc.handle_chunk_ack_in_base(
                &base,
                &serde_json::json!({ "session_id": "vc_1/../../", "chunk_index": 0, "sha256": dummy_sha }),
            )
            .await
            .is_err()
        );
        assert!(outside_sentinel.exists());

        // Negative chunk_index rejected
        assert!(
            svc.handle_chunk_ack_in_base(
                &base,
                &serde_json::json!({ "session_id": unowned_id, "chunk_index": -1, "sha256": dummy_sha }),
            )
            .await
            .is_err()
        );

        // Valid-format but unowned session rejected without deletion
        let err_unowned = svc.handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": unowned_id, "chunk_index": 0, "sha256": dummy_sha }),
        )
        .await
        .expect_err("unowned session must fail");
        assert!(err_unowned.contains("Unknown session"), "unexpected err: {err_unowned}");
        assert!(unowned_chunk.exists(), "unowned chunk must remain");

        let _ = std::fs::remove_dir_all(&root);
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn test_handle_chunk_ack_rejects_symlinks() {
        use std::os::unix::fs::symlink;
        let svc = DiscordService::new();

        let root = std::env::temp_dir().join(format!("mconnect-ack-sym-{}", uuid::Uuid::new_v4()));
        let base = root.join("recordings");
        let outside = root.join("outside");
        std::fs::create_dir_all(&base).unwrap();
        std::fs::create_dir_all(&outside).unwrap();

        let outside_chunk = outside.join("chunk_0000.opus");
        std::fs::write(&outside_chunk, b"secret").unwrap();
        let sha = compute_sha256_hex(b"secret");

        // Case 1: symlinked session directory pointing outside base
        let sym_session_id = "vc_1000000001_0123456789abcdef0123456789abcdef";
        let sym_dir = base.join(sym_session_id);
        symlink(&outside, &sym_dir).unwrap();
        svc.register_owned_session(sym_session_id, sym_dir);
        svc.record_sent_chunk_if_unsent(sym_session_id, 0, &sha);

        let err = svc.handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": sym_session_id, "chunk_index": 0, "sha256": sha }),
        )
        .await
        .expect_err("symlinked session dir must fail");
        assert!(err.contains("symlink"), "unexpected err: {err}");
        assert!(outside_chunk.exists(), "target file must survive symlinked dir ack");

        // Case 2: real session dir containing a symlinked chunk file pointing outside
        let file_session_id = "vc_1000000002_0123456789abcdef0123456789abcdef";
        let real_dir = base.join(file_session_id);
        std::fs::create_dir_all(&real_dir).unwrap();
        symlink(&outside_chunk, real_dir.join("chunk_0000.opus")).unwrap();
        svc.register_owned_session(file_session_id, real_dir);
        svc.record_sent_chunk_if_unsent(file_session_id, 0, &sha);

        let err2 = svc.handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": file_session_id, "chunk_index": 0, "sha256": sha }),
        )
        .await
        .expect_err("symlinked chunk file must fail");
        assert!(err2.contains("symlink"), "unexpected err: {err2}");
        assert!(outside_chunk.exists(), "target file must survive symlinked chunk ack");

        if let Ok(mut map) = svc.recording_sessions.lock() {
            map.remove(sym_session_id);
            map.remove(file_session_id);
        }
        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn test_handle_chunk_ack_requires_sha256_and_prevents_duplicates() {
        let svc = DiscordService::new();
        let root = std::env::temp_dir().join(format!("mconnect-ack-ok-{}", uuid::Uuid::new_v4()));
        let base = root.join("recordings");
        let session_id = "vc_1728879999_abcdef0123456789abcdef0123456789";
        let session_dir = ensure_recordings_session_dir(&base, session_id).unwrap();

        let chunk0 = session_dir.join("chunk_0000.opus");
        std::fs::write(&chunk0, b"opus-data").unwrap();
        let good_sha = compute_sha256_hex(b"opus-data");
        let bad_sha = compute_sha256_hex(b"wrong-data");
        svc.register_owned_session(session_id, session_dir.clone());
        assert!(svc.record_sent_chunk_if_unsent(session_id, 0, &good_sha));

        // Missing sha256 must fail without deleting file
        assert!(
            svc.handle_chunk_ack_in_base(
                &base,
                &serde_json::json!({ "session_id": session_id, "chunk_index": 0 }),
            )
            .await
            .is_err()
        );
        assert!(chunk0.exists(), "chunk must survive missing sha256 ack");

        // Mismatched sha256 must fail without deleting file
        let err_mismatch = svc.handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": session_id, "chunk_index": 0, "sha256": bad_sha }),
        )
        .await
        .expect_err("mismatched sha256 must fail");
        assert!(err_mismatch.contains("SHA-256 mismatch"), "unexpected err: {err_mismatch}");
        assert!(chunk0.exists(), "chunk must survive mismatched sha256 ack");

        // Matching sha256 deletes file and cleans up empty dir
        let ok = svc.handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": session_id, "chunk_index": 0, "sha256": good_sha }),
        )
        .await
        .expect("verified chunk ack must succeed");
        assert!(ok.contains("acknowledged and removed"));
        assert!(!chunk0.exists(), "owned chunk file must be deleted");
        assert!(!session_dir.exists(), "empty inactive session dir must be cleaned up");

        // Duplicate ack must be rejected
        let dup = svc.handle_chunk_ack_in_base(
            &base,
            &serde_json::json!({ "session_id": session_id, "chunk_index": 0, "sha256": good_sha }),
        )
        .await;
        assert!(dup.is_err(), "duplicate ack must return Err");

        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn test_decide_default_source_restore() {
        // Nothing saved / saved was the virtual mic itself: never touch the default.
        assert_eq!(
            decide_default_source_restore(None, Some("bluez_input.1")),
            DefaultSourceRestore::Nothing
        );
        assert_eq!(
            decide_default_source_restore(Some("desx_mic".to_string()), Some("desx_mic")),
            DefaultSourceRestore::Nothing
        );

        // Still on desx_mic (or unreadable): restore the saved source.
        assert_eq!(
            decide_default_source_restore(Some("bluez_input.1".to_string()), Some("desx_mic")),
            DefaultSourceRestore::Restore("bluez_input.1".to_string())
        );
        assert_eq!(
            decide_default_source_restore(Some("bluez_input.1".to_string()), None),
            DefaultSourceRestore::Restore("bluez_input.1".to_string())
        );

        // Already the current default: no write needed.
        assert_eq!(
            decide_default_source_restore(Some("bluez_input.1".to_string()), Some("bluez_input.1")),
            DefaultSourceRestore::Nothing
        );

        // The user chose a different source while the mic was active: keep it.
        assert_eq!(
            decide_default_source_restore(
                Some("bluez_input.1".to_string()),
                Some("alsa_input.pci-0000_00_1f.3.analog-stereo")
            ),
            DefaultSourceRestore::KeepUserChoice {
                saved: "bluez_input.1".to_string(),
                current: "alsa_input.pci-0000_00_1f.3.analog-stereo".to_string(),
            }
        );
    }

    #[tokio::test]
    async fn test_stop_phone_mic_inactive_is_noop() {
        let svc = DiscordService::new();
        let rt = crate::runtime_state::RuntimeState::new();
        assert!(!svc.is_mic_active.load(Ordering::SeqCst));
        assert!(svc.previous_default_source.lock().await.is_none());

        // Neither active nor any saved source: must early-return without running
        // pactl or moving Discord's capture stream.
        let res = svc.stop_phone_mic(&rt).await.unwrap();
        assert_eq!(res, "Phone microphone is not active");
        assert!(!svc.is_mic_active.load(Ordering::SeqCst));
        assert!(svc.previous_default_source.lock().await.is_none());
        assert!(!rt.is_mic_active());
    }

    #[tokio::test]
    async fn test_broadcast_chunk_marks_sent_only_when_delivered() {
        use tokio::sync::broadcast;

        let svc = DiscordService::new();
        let root = std::env::temp_dir().join(format!("mconnect-chunk-deliver-{}", uuid::Uuid::new_v4()));
        let session_id = generate_session_id();
        let session_dir = root.join(&session_id);
        std::fs::create_dir_all(&session_dir).unwrap();
        let chunk0 = session_dir.join("chunk_0000.opus");
        std::fs::write(&chunk0, b"chunk-0-payload").unwrap();
        svc.register_owned_session(&session_id, session_dir.clone());

        let sent_snapshot = |svc: &DiscordService| {
            svc.recording_sessions
                .lock()
                .unwrap()
                .get(&session_id)
                .map(|s| s.sent_chunks.clone())
                .unwrap_or_default()
        };

        // 1. No broadcaster registered at all: not delivered, not marked sent.
        assert!(!svc.broadcast_chunk_if_unsent(&session_id, &chunk0, 0, false).await);
        assert!(sent_snapshot(&svc).is_empty(), "chunk must stay unsent with no broadcaster");

        // 2. Broadcaster registered, but zero receivers: not delivered, not marked.
        let (tx, rx) = broadcast::channel(8);
        svc.set_event_broadcaster(tx.clone()).await;
        drop(rx);
        assert_eq!(tx.receiver_count(), 0);
        assert!(!svc.broadcast_chunk_if_unsent(&session_id, &chunk0, 0, false).await);
        assert!(sent_snapshot(&svc).is_empty(), "chunk must stay unsent with zero receivers");

        // 3. A receiver is listening: delivered and only then marked sent.
        let mut rx2 = tx.subscribe();
        assert!(svc.broadcast_chunk_if_unsent(&session_id, &chunk0, 0, false).await);
        let msg = rx2.try_recv().expect("chunk event must be delivered");
        let payload = msg.payload.expect("payload present");
        assert_eq!(payload["event_type"], "discord_recording_chunk");
        assert_eq!(payload["data"]["session_id"], session_id);
        assert_eq!(payload["data"]["chunk_index"], 0);
        assert_eq!(payload["data"]["is_last"], false);
        let expected_sha = compute_sha256_hex(b"chunk-0-payload");
        assert_eq!(payload["data"]["sha256"], expected_sha);
        assert_eq!(
            sent_snapshot(&svc).get(&0),
            Some(&expected_sha),
            "sent_chunks records the digest only after delivery"
        );

        // Already marked sent: re-broadcast is suppressed (no duplicate chunk).
        assert!(!svc.broadcast_chunk_if_unsent(&session_id, &chunk0, 0, false).await);
        assert!(rx2.try_recv().is_err());

        if let Ok(mut map) = svc.recording_sessions.lock() {
            map.remove(&session_id);
        }
        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn test_recording_lifecycle_mutex_blocks_stop_and_switch() {
        let svc = Arc::new(DiscordService::new());
        let rt = crate::runtime_state::RuntimeState::new();

        // Simulate an in-flight lifecycle operation holding the lock.
        let guard = svc.recording_lifecycle.lock().await;

        let svc_stop = Arc::clone(&svc);
        let rt_stop = rt.clone();
        let stop_task = tokio::spawn(async move {
            svc_stop.stop_vc_record_internal(false, &rt_stop).await
        });
        let svc_switch = Arc::clone(&svc);
        let switch_task = tokio::spawn(async move {
            svc_switch.switch_recording_stream(true).await;
        });

        tokio::time::sleep(Duration::from_millis(60)).await;
        assert!(!stop_task.is_finished(), "stop must wait for recording_lifecycle");
        assert!(!switch_task.is_finished(), "switch must wait for recording_lifecycle");

        drop(guard);

        let stop_res = tokio::time::timeout(Duration::from_secs(2), stop_task)
            .await
            .expect("stop must finish after lock release")
            .unwrap();
        assert_eq!(stop_res.as_deref(), Ok("No active recording to stop"));
        tokio::time::timeout(Duration::from_secs(2), switch_task)
            .await
            .expect("switch must finish after lock release")
            .unwrap();
    }

    #[cfg(unix)]
    #[tokio::test]
    async fn test_stop_finalizes_only_captured_session_not_newer_session() {
        let svc = Arc::new(DiscordService::new());
        let rt = crate::runtime_state::RuntimeState::new();
        let root = std::env::temp_dir().join(format!("mconnect-stop-capture-{}", uuid::Uuid::new_v4()));
        let session_a = generate_session_id();
        let session_b = generate_session_id();
        let dir_a = root.join(&session_a);
        let dir_b = root.join(&session_b);
        std::fs::create_dir_all(&dir_a).unwrap();
        std::fs::create_dir_all(&dir_b).unwrap();
        svc.register_owned_session(&session_a, dir_a.clone());
        svc.register_owned_session(&session_b, dir_b.clone());
        *svc.active_session_id.lock().await = Some(session_a.clone());
        svc.is_recording.store(true, Ordering::SeqCst);
        rt.set_recording_active(true);

        // Fake ffmpeg child that exits on its own after ~1 s so the stop spends
        // time inside stop_ffmpeg_child while holding recording_lifecycle.
        let child = tokio::process::Command::new("sleep")
            .arg("1")
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .kill_on_drop(true)
            .spawn()
            .expect("spawn sleep as fake ffmpeg");
        *svc.record_child.lock().await = Some(child);

        let svc_stop = Arc::clone(&svc);
        let rt_stop = rt.clone();
        let stop_task = tokio::spawn(async move {
            svc_stop.stop_vc_record_internal(false, &rt_stop).await
        });

        tokio::time::sleep(Duration::from_millis(150)).await;
        assert!(!stop_task.is_finished(), "stop should still be finalizing ffmpeg");

        // Simulate a newer session installed while the stop is waiting. A real
        // start cannot do this (it blocks on recording_lifecycle), this proves
        // the captured-session guard as well.
        *svc.active_session_id.lock().await = Some(session_b.clone());
        svc.is_recording.store(true, Ordering::SeqCst);

        let res = tokio::time::timeout(Duration::from_secs(3), stop_task)
            .await
            .expect("stop must complete")
            .unwrap();
        assert_eq!(res.as_deref(), Ok("Recording stopped; segments kept on desktop"));
        assert_eq!(
            svc.active_session_id.lock().await.as_deref(),
            Some(session_b.as_str()),
            "the newer session must not be stolen/cleared by the older stop"
        );
        assert!(svc.is_recording.load(Ordering::SeqCst), "newer session stays active");
        assert!(dir_a.exists(), "sync_to_phone=false keeps desktop segments");

        if let Ok(mut map) = svc.recording_sessions.lock() {
            map.remove(&session_a);
            map.remove(&session_b);
        }
        let _ = std::fs::remove_dir_all(&root);
    }
}

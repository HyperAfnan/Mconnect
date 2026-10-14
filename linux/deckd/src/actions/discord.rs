#![allow(clippy::collapsible_if)]

use serde::{Deserialize, Serialize};
use std::io::Write;
use std::path::PathBuf;
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, LazyLock};
use tokio::sync::Mutex;
use tracing::{info, warn};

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

static MIC_STDIN: LazyLock<Arc<Mutex<Option<ChildStdin>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

static MIC_MODULE_ID: LazyLock<Arc<Mutex<Option<String>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

static PACAT_CHILD: LazyLock<Arc<Mutex<Option<Child>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

static MIC_CHUNK_COUNTER: std::sync::atomic::AtomicU64 =
    std::sync::atomic::AtomicU64::new(0);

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

async fn send_recording_chunk(session_id: &str, chunk_index: usize, is_last: bool, data_b64: &str) {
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

/// Starts dual-stream recording of Discord VC (segmented 10s chunks synced to phone)
pub async fn start_vc_record() -> Result<String, String> {
    let mut lock = RECORD_CHILD.lock().await;
    if lock.is_some() {
        return Ok("VC recording is already active".to_string());
    }

    let timestamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);

    let session_id = format!("vc_{}", timestamp);
    let session_dir = PathBuf::from(format!("/tmp/desx_recordings/{}", session_id));
    let _ = std::fs::create_dir_all(&session_dir);

    {
        let mut sess_lock = ACTIVE_SESSION_ID.lock().await;
        *sess_lock = Some(session_id.clone());
    }

    let pattern = session_dir.join("chunk_%04d.opus");
    let pattern_str = pattern.to_string_lossy().to_string();

    info!(session = %session_id, "Starting Discord VC 10-second segmented recording synced to phone");

    let child = Command::new("ffmpeg")
        .arg("-y")
        .arg("-f").arg("pulse")
        .arg("-i").arg("default")
        .arg("-f").arg("pulse")
        .arg("-i").arg("@DEFAULT_SOURCE@")
        .arg("-filter_complex").arg("amix=inputs=2:duration=longest")
        .arg("-c:a").arg("libopus")
        .arg("-b:a").arg("64k")
        .arg("-f").arg("segment")
        .arg("-segment_time").arg("10")
        .arg("-reset_timestamps").arg("1")
        .arg(&pattern_str)
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn ffmpeg: {}", e))?;

    *lock = Some(child);
    IS_RECORDING.store(true, Ordering::SeqCst);

    let _ = Command::new("notify-send")
        .arg("-i").arg("media-record")
        .arg("desx Call Recording")
        .arg("Recording Discord VC (streaming 10s chunks to phone)")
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
    let mut lock = RECORD_CHILD.lock().await;
    let mut child = match lock.take() {
        Some(c) => c,
        None => return Ok("No active recording to stop".to_string()),
    };

    IS_RECORDING.store(false, Ordering::SeqCst);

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

    if let Some(session_id) = session_id {
        let session_dir = PathBuf::from(format!("/tmp/desx_recordings/{}", session_id));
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

    let _ = Command::new("notify-send")
        .arg("-i").arg("document-save")
        .arg("desx Call Recording")
        .arg("Recording finalized and uploaded to phone")
        .spawn();

    info!("Discord VC recording finalized");
    Ok("Recording stopped and synced to phone".to_string())
}

pub async fn handle_chunk_ack(params: &serde_json::Value) -> Result<String, String> {
    let session_id = params
        .get("session_id")
        .or_else(|| params.get("params").and_then(|p| p.get("session_id")))
        .and_then(|v| v.as_str())
        .ok_or_else(|| "Missing 'session_id' parameter".to_string())?;

    let chunk_index = params
        .get("chunk_index")
        .or_else(|| params.get("params").and_then(|p| p.get("chunk_index")))
        .and_then(|v| v.as_u64().or_else(|| v.as_i64().map(|i| i as u64)))
        .ok_or_else(|| "Missing 'chunk_index' parameter".to_string())? as usize;

    let chunk_path = PathBuf::from(format!("/tmp/desx_recordings/{}/chunk_{:04}.opus", session_id, chunk_index));
    if chunk_path.exists() {
        let _ = std::fs::remove_file(&chunk_path);
        info!(session = %session_id, chunk = chunk_index, "Phone acknowledged chunk: deleted temporary file from desktop");
    }

    // If recording is stopped and folder is empty, remove session folder
    if !IS_RECORDING.load(Ordering::SeqCst) {
        let session_dir = PathBuf::from(format!("/tmp/desx_recordings/{}", session_id));
        if let Ok(mut entries) = std::fs::read_dir(&session_dir) {
            if entries.next().is_none() {
                let _ = std::fs::remove_dir(&session_dir);
                info!(session = %session_id, "All chunks synced and removed; cleaned up temporary desktop session directory");
            }
        }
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

/// Sets up PipeWire virtual microphone sink and launches pacat feeder
pub async fn start_phone_mic() -> Result<String, String> {
    let mut stdin_lock = MIC_STDIN.lock().await;
    if stdin_lock.is_some() {
        return Ok("Phone microphone is already active".to_string());
    }

    // 0. Clean up any stale modules or pacat processes first
    let _ = Command::new("pkill").arg("-9").arg("-f").arg("pacat.*desx_mic").status();
    if let Ok(output) = Command::new("pactl").arg("list").arg("short").arg("modules").output() {
        let text = String::from_utf8_lossy(&output.stdout);
        for line in text.lines() {
            if line.contains("sink_name=desx_mic") {
                if let Some(mod_id) = line.split_whitespace().next() {
                    let _ = Command::new("pactl").arg("unload-module").arg(mod_id).status();
                }
            }
        }
    }

    // 1. Create PipeWire null sink with explicit mono format and rate
    let output = Command::new("pactl")
        .arg("load-module")
        .arg("module-null-sink")
        .arg("sink_name=desx_mic")
        .arg("sink_properties=device.description=\"desx_Phone_Microphone\"")
        .arg("rate=48000")
        .arg("channels=1")
        .arg("channel_map=mono")
        .output()
        .map_err(|e| format!("Failed to load null sink module: {}", e))?;

    let module_id = String::from_utf8_lossy(&output.stdout).trim().to_string();
    if !module_id.chars().all(|c| c.is_ascii_digit()) {
        warn!(output = %module_id, "Failed to load desx_mic null-sink");
    } else {
        let mut mod_lock = MIC_MODULE_ID.lock().await;
        *mod_lock = Some(module_id);
    }

    // 2. Set default source to desx_mic.monitor so Discord and apps pick it up
    let _ = Command::new("pactl")
        .arg("set-default-source")
        .arg("desx_mic.monitor")
        .status();

    // 3. Normalize volume to 100% and ensure unmuted
    let _ = Command::new("pactl").arg("set-sink-volume").arg("desx_mic").arg("100%").status();
    let _ = Command::new("pactl").arg("set-source-volume").arg("desx_mic.monitor").arg("100%").status();
    let _ = Command::new("pactl").arg("set-sink-mute").arg("desx_mic").arg("0").status();
    let _ = Command::new("pactl").arg("set-source-mute").arg("desx_mic.monitor").arg("0").status();

    // 4. Spawn pacat feeder reading from stdin with low-latency parameters
    let mut child = Command::new("pacat")
        .arg("--playback")
        .arg("--device=desx_mic")
        .arg("--format=s16le")
        .arg("--rate=48000")
        .arg("--channels=1")
        .arg("--latency-msec=20")
        .arg("--process-time-msec=10")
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
        MIC_CHUNK_COUNTER.store(0, Ordering::SeqCst);

        let _ = Command::new("notify-send")
            .arg("-i").arg("audio-input-microphone")
            .arg("desx Phone Microphone")
            .arg("Phone is now streaming microphone input to desktop")
            .spawn();

        info!("Phone microphone active and feeding into desx_mic");
        Ok("Phone microphone activated".to_string())
    } else {
        Err("Failed to open pacat stdin".to_string())
    }
}

/// Writes incoming binary PCM audio chunk to pacat stdin
pub async fn write_phone_mic_chunk(chunk: &[u8]) {
    if !IS_MIC_ACTIVE.load(Ordering::SeqCst) {
        return;
    }
    let count = MIC_CHUNK_COUNTER.fetch_add(1, Ordering::SeqCst);
    if count % 50 == 0 {
        let mut sum_squares = 0.0f64;
        let mut samples = 0usize;
        for c in chunk.chunks_exact(2) {
            let sample = i16::from_le_bytes([c[0], c[1]]) as f64;
            sum_squares += sample * sample;
            samples += 1;
        }
        let rms = if samples > 0 { (sum_squares / samples as f64).sqrt() } else { 0.0 };
        info!(chunk_num = count, bytes = chunk.len(), rms = format!("{:.1}", rms), "Feeding mic chunk to pacat");
    }
    let mut lock = MIC_STDIN.lock().await;
    if let Some(stdin) = lock.as_mut() {
        let _ = stdin.write_all(chunk);
        let _ = stdin.flush();
    }
}

/// Stops phone microphone and cleans up PipeWire module
pub async fn stop_phone_mic() -> Result<String, String> {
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
    IS_MIC_ACTIVE.store(false, Ordering::SeqCst);

    let mut mod_lock = MIC_MODULE_ID.lock().await;
    if let Some(mod_id) = mod_lock.take() {
        let _ = Command::new("pactl")
            .arg("unload-module")
            .arg(&mod_id)
            .status();
    }

    let _ = Command::new("notify-send")
        .arg("-i").arg("audio-input-microphone-muted")
        .arg("desx Phone Microphone")
        .arg("Phone microphone stopped")
        .spawn();

    info!("Phone microphone stopped");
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
    fn test_detect_discord_state() {
        let state = detect_discord_state();
        println!("Discord state: {:?}", state);
        if state.in_vc {
            assert!(state.channel_title.is_some());
        }
    }
}

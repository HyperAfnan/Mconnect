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

/// Starts dual-stream recording of Discord VC (everyone's audio: incoming voice + mic)
pub async fn start_vc_record() -> Result<String, String> {
    let mut lock = RECORD_CHILD.lock().await;
    if lock.is_some() {
        return Ok("VC recording is already active".to_string());
    }

    let rec_dir = dirs::home_dir()
        .map(|h| h.join("Recordings"))
        .unwrap_or_else(|| PathBuf::from("/tmp"));
    let _ = std::fs::create_dir_all(&rec_dir);

    let timestamp = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let file_path = rec_dir.join(format!("discord_vc_{}.ogg", timestamp));
    let file_str = file_path.to_string_lossy().to_string();

    info!(file = %file_str, "Starting Discord VC dual-stream recording");

    let child = Command::new("ffmpeg")
        .arg("-y")
        .arg("-f").arg("pulse")
        .arg("-i").arg("default")
        .arg("-f").arg("pulse")
        .arg("-i").arg("@DEFAULT_SOURCE@")
        .arg("-filter_complex").arg("amix=inputs=2:duration=longest")
        .arg("-c:a").arg("libvorbis")
        .arg(&file_str)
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
        .arg("Recording Discord VC (Everyone's audio)")
        .spawn();

    Ok(format!("Started recording to {}", file_str))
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

    let _ = Command::new("notify-send")
        .arg("-i").arg("document-save")
        .arg("desx Call Recording")
        .arg("Recording saved in ~/Recordings/")
        .spawn();

    info!("Discord VC recording saved");
    Ok("Recording stopped and saved to ~/Recordings/".to_string())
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

    // 1. Create PipeWire null sink
    let output = Command::new("pactl")
        .arg("load-module")
        .arg("module-null-sink")
        .arg("sink_name=desx_mic")
        .arg("sink_properties=device.description=\"desx_Phone_Microphone\"")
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

    // 3. Normalize volume to 100%
    let _ = Command::new("pactl")
        .arg("set-sink-volume")
        .arg("desx_mic")
        .arg("100%")
        .status();
    let _ = Command::new("pactl")
        .arg("set-source-volume")
        .arg("desx_mic.monitor")
        .arg("100%")
        .status();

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
        IS_MIC_ACTIVE.store(true, Ordering::SeqCst);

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

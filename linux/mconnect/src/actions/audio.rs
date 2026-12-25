#![allow(clippy::collapsible_if, clippy::redundant_pattern_matching)]

use tokio::process::Command;
use tracing::{info, warn};

pub async fn change_volume(increase: bool) -> Result<String, String> {
    let delta = if increase { "5%+" } else { "5%-" };

    // Try PipeWire wpctl first
    let wpctl_result = Command::new("wpctl")
        .args(["set-volume", "@DEFAULT_AUDIO_SINK@", delta])
        .output()
        .await;

    if let Ok(out) = wpctl_result {
        if out.status.success() {
            info!(delta = %delta, "PipeWire volume adjusted via wpctl");
            return Ok(format!("Volume {}", if increase { "+5%" } else { "-5%" }));
        }
    }

    // Fallback to amixer / ALSA
    let amixer_result = Command::new("amixer")
        .args(["set", "Master", delta])
        .output()
        .await;

    if let Ok(out) = amixer_result {
        if out.status.success() {
            info!(delta = %delta, "ALSA volume adjusted via amixer");
            return Ok(format!("Volume {}", if increase { "+5%" } else { "-5%" }));
        }
    }

    warn!("Neither wpctl nor amixer succeeded in setting volume");
    Err("Failed to set audio volume on host system".to_string())
}

pub async fn toggle_mute() -> Result<String, String> {
    // Try PipeWire wpctl
    let wpctl_result = Command::new("wpctl")
        .args(["set-mute", "@DEFAULT_AUDIO_SINK@", "toggle"])
        .output()
        .await;

    if let Ok(out) = wpctl_result {
        if out.status.success() {
            info!("PipeWire mute toggled via wpctl");
            return Ok("Mute toggled".to_string());
        }
    }

    // Fallback to amixer
    let amixer_result = Command::new("amixer")
        .args(["set", "Master", "toggle"])
        .output()
        .await;

    if let Ok(out) = amixer_result {
        if out.status.success() {
            info!("ALSA mute toggled via amixer");
            return Ok("Mute toggled".to_string());
        }
    }

    warn!("Neither wpctl nor amixer succeeded in toggling mute");
    Err("Failed to toggle audio mute on host system".to_string())
}

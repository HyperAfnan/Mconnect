use std::process::Stdio;
use std::time::Duration;
use tokio::process::Command;
use tracing::{info, warn};

async fn spawn_detached(cmd: &str, args: &[&str]) -> Result<(), String> {
    let mut child = Command::new(cmd)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn {cmd}: {e}"))?;

    tokio::spawn(async move {
        let _ = child.wait().await;
    });
    Ok(())
}

pub async fn lock_session() -> Result<String, String> {
    // Try standard systemd loginctl session lock
    let loginctl = tokio::time::timeout(
        Duration::from_secs(2),
        Command::new("loginctl")
            .arg("lock-session")
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status(),
    )
    .await;

    if let Ok(Ok(status)) = loginctl {
        if status.success() {
            info!("Desktop session locked via loginctl");
            return Ok("Session locked".to_string());
        }
    }

    // Try Wayland lockers
    for locker in ["hyprlock", "swaylock", "waylock"] {
        if spawn_detached(locker, &[]).await.is_ok() {
            info!("Session locked via locker binary");
            return Ok("Session locked".to_string());
        }
    }

    warn!("Failed to lock session");
    Err("Could not lock desktop session".to_string())
}

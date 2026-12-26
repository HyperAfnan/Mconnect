use std::process::Stdio;
use std::time::Duration;
use tokio::process::Command;
use tracing::{info, warn};

const XDG_SETTINGS_TIMEOUT: Duration = Duration::from_secs(2);

/// Validates a `.desktop` file identifier returned by `xdg-settings` so it cannot
/// contain path traversal or unexpected shell/CLI syntax.
pub fn validate_desktop_id(raw: &str) -> Option<&str> {
    let id = raw.trim();
    if id.is_empty() || !id.ends_with(".desktop") || id.len() > 128 {
        return None;
    }
    if id
        .bytes()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.'))
    {
        if id.contains("..") {
            return None;
        }
        Some(id)
    } else {
        None
    }
}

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

async fn resolve_default_browser_desktop_id() -> Option<String> {
    let output = tokio::time::timeout(
        XDG_SETTINGS_TIMEOUT,
        Command::new("xdg-settings")
            .args(["get", "default-web-browser"])
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .output(),
    )
    .await
    .ok()?
    .ok()?;

    if !output.status.success() {
        return None;
    }
    let text = String::from_utf8_lossy(&output.stdout);
    validate_desktop_id(&text).map(|s| s.to_string())
}

pub async fn launch_browser() -> Result<String, String> {
    // Check if BROWSER environment variable is set
    if let Ok(browser) = std::env::var("BROWSER") {
        let trimmed = browser.trim();
        if !trimmed.is_empty() && spawn_detached(trimmed, &[]).await.is_ok() {
            info!(browser = %trimmed, "Default browser launched");
            return Ok(format!("Launched {trimmed}"));
        }
    }

    // Launch the configured default browser .desktop entry without a hardcoded URL
    if let Some(desktop_id) = resolve_default_browser_desktop_id().await {
        if spawn_detached("gtk-launch", &[&desktop_id]).await.is_ok() {
            info!(desktop_id = %desktop_id, "Default browser launched via gtk-launch");
            return Ok(format!("Launched {desktop_id}"));
        }
    }

    // Fallback list of common browsers
    for candidate in ["firefox", "google-chrome-stable", "chromium", "brave"] {
        if spawn_detached(candidate, &[]).await.is_ok() {
            info!(browser = %candidate, "Browser launched from allowlist");
            return Ok(format!("Launched {candidate}"));
        }
    }

    warn!("No compatible browser found on system");
    Err("No compatible web browser found".to_string())
}

pub async fn launch_terminal() -> Result<String, String> {
    if let Ok(term) = std::env::var("TERMINAL") {
        let trimmed = term.trim();
        if !trimmed.is_empty() && spawn_detached(trimmed, &[]).await.is_ok() {
            info!(terminal = %trimmed, "Terminal launched from environment");
            return Ok(format!("Launched {trimmed}"));
        }
    }

    // Common terminal emulators on Arch Linux (Wayland & X11)
    for candidate in [
        "foot",
        "kitty",
        "alacritty",
        "wezterm",
        "ghostty",
        "konsole",
        "gnome-terminal",
        "xterm",
    ] {
        if spawn_detached(candidate, &[]).await.is_ok() {
            info!(terminal = %candidate, "Terminal launched from allowlist");
            return Ok(format!("Launched {candidate}"));
        }
    }

    warn!("No compatible terminal emulator found on system");
    Err("No compatible terminal emulator found".to_string())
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
            info!(locker = %locker, "Session locked via locker binary");
            return Ok("Session locked".to_string());
        }
    }

    warn!("Failed to lock session");
    Err("Could not lock desktop session".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_validate_desktop_id() {
        assert_eq!(validate_desktop_id("firefox.desktop\n"), Some("firefox.desktop"));
        assert_eq!(
            validate_desktop_id("org.mozilla.firefox.desktop"),
            Some("org.mozilla.firefox.desktop")
        );
        assert_eq!(validate_desktop_id("google-chrome.desktop"), Some("google-chrome.desktop"));

        for bad in [
            "",
            "firefox",
            "../evil.desktop",
            "/usr/share/applications/firefox.desktop",
            "foo;rm.desktop",
            "a b.desktop",
        ] {
            assert!(validate_desktop_id(bad).is_none(), "expected None for {bad:?}");
        }
    }
}

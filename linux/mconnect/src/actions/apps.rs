#![allow(clippy::collapsible_if, clippy::redundant_pattern_matching)]

use tokio::process::Command;
use tracing::{info, warn};

pub async fn launch_browser() -> Result<String, String> {
    // Check if BROWSER environment variable is set
    if let Ok(browser) = std::env::var("BROWSER") {
        if let Ok(_) = Command::new(&browser).spawn() {
            info!(browser = %browser, "Default browser launched");
            return Ok(format!("Launched {browser}"));
        }
    }

    // Try xdg-open
    if let Ok(_) = Command::new("xdg-open").arg("https://google.com").spawn() {
        info!("Browser launched via xdg-open");
        return Ok("Browser launched".to_string());
    }

    // Fallback list of common browsers
    for candidate in ["firefox", "google-chrome-stable", "chromium", "brave"] {
        if let Ok(_) = Command::new(candidate).spawn() {
            info!(browser = %candidate, "Browser launched from allowlist");
            return Ok(format!("Launched {candidate}"));
        }
    }

    warn!("No compatible browser found on system");
    Err("No compatible web browser found".to_string())
}

pub async fn launch_terminal() -> Result<String, String> {
    if let Ok(term) = std::env::var("TERMINAL") {
        if let Ok(_) = Command::new(&term).spawn() {
            info!(terminal = %term, "Terminal launched from environment");
            return Ok(format!("Launched {term}"));
        }
    }

    // Common terminal emulators on Arch Linux (Wayland & X11)
    for candidate in ["foot", "kitty", "alacritty", "wezterm", "ghostty", "konsole", "gnome-terminal", "xterm"] {
        if let Ok(_) = Command::new(candidate).spawn() {
            info!(terminal = %candidate, "Terminal launched from allowlist");
            return Ok(format!("Launched {candidate}"));
        }
    }

    warn!("No compatible terminal emulator found on system");
    Err("No compatible terminal emulator found".to_string())
}

pub async fn lock_session() -> Result<String, String> {
    // Try standard systemd loginctl session lock
    let loginctl = Command::new("loginctl")
        .arg("lock-session")
        .output()
        .await;

    if let Ok(out) = loginctl {
        if out.status.success() {
            info!("Desktop session locked via loginctl");
            return Ok("Session locked".to_string());
        }
    }

    // Try Wayland lockers
    for locker in ["hyprlock", "swaylock", "waylock"] {
        if let Ok(_) = Command::new(locker).spawn() {
            info!(locker = %locker, "Session locked via locker binary");
            return Ok("Session locked".to_string());
        }
    }

    warn!("Failed to lock session");
    Err("Could not lock desktop session".to_string())
}

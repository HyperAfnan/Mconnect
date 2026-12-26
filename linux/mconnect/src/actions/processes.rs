use serde::{Deserialize, Serialize};
use std::fs;
use std::path::Path;
use std::sync::LazyLock;
use tracing::{info, warn};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct ProcessTask {
    pub pid: u32,
    pub name: String,
    pub rss_mb: u64,
    pub percent: f32,
}

const CRITICAL_COMPONENTS: &[&str] = &[
    "systemd",
    "mconnect",
    "niri",
    "sway",
    "hyprland",
    "kwin_wayland",
    "gnome-shell",
    "Xorg",
    "Xwayland",
    "waybar",
    "dms",
    "quickshell",
    "pipewire",
    "pipewire-pulse",
    "wireplumber",
    "pulseaudio",
    "dbus-daemon",
    "dbus-broker",
    "polkitd",
    "login",
    "agetty",
    "init",
];

static PAGE_SIZE_BYTES: LazyLock<u64> = LazyLock::new(|| {
    #[cfg(unix)]
    {
        // SAFETY: sysconf(_SC_PAGESIZE) is thread-safe and has no preconditions.
        let val = unsafe { libc::sysconf(libc::_SC_PAGESIZE) };
        if val > 0 {
            val as u64
        } else {
            4096
        }
    }
    #[cfg(not(unix))]
    {
        4096
    }
});

pub fn page_size_bytes() -> u64 {
    *PAGE_SIZE_BYTES
}

pub fn resident_pages_to_mb(resident_pages: u64, page_size: u64) -> u64 {
    resident_pages.saturating_mul(page_size) / (1024 * 1024)
}

pub fn is_protected_component(proc_name: &str) -> bool {
    let trimmed = proc_name.trim();
    CRITICAL_COMPONENTS
        .iter()
        .any(|protected| protected.eq_ignore_ascii_case(trimmed))
}

/// Strictly parses a target PID from command parameters, rejecting negative,
/// zero, and overflowing values so `libc::kill` can never target process groups.
pub fn parse_target_pid(params: &serde_json::Value) -> Result<i32, String> {
    let pid_val = params
        .get("pid")
        .or_else(|| params.get("params").and_then(|p| p.get("pid")))
        .ok_or_else(|| "Missing required parameter 'pid'".to_string())?;

    let raw_i64 = if let Some(u) = pid_val.as_u64() {
        i64::try_from(u).map_err(|_| format!("Invalid PID '{u}' (out of range)"))?
    } else if let Some(i) = pid_val.as_i64() {
        i
    } else if let Some(s) = pid_val.as_str() {
        s.trim()
            .parse::<i64>()
            .map_err(|_| format!("Invalid PID '{s}'"))?
    } else {
        return Err("Missing required parameter 'pid'".to_string());
    };

    if raw_i64 <= 0 {
        return Err(format!("Invalid PID '{raw_i64}' (must be positive)"));
    }

    i32::try_from(raw_i64).map_err(|_| format!("Invalid PID '{raw_i64}' (out of range)"))
}

/// Collects top RAM consuming processes from /proc
pub fn get_top_ram_processes(limit: usize, total_ram_mb: u64) -> Vec<ProcessTask> {
    let proc_dir = match fs::read_dir("/proc") {
        Ok(d) => d,
        Err(e) => {
            warn!("Failed to read /proc: {}", e);
            return Vec::new();
        }
    };

    let page_size = page_size_bytes();
    let mut tasks = Vec::new();

    for entry in proc_dir.flatten() {
        let file_name = entry.file_name();
        let name_str = file_name.to_string_lossy();

        let pid: u32 = match name_str.parse() {
            Ok(p) => p,
            Err(_) => continue,
        };

        if pid <= 2 {
            continue;
        }

        let pid_path = entry.path();
        let statm_path = pid_path.join("statm");
        let statm_content = match fs::read_to_string(&statm_path) {
            Ok(c) => c,
            Err(_) => continue,
        };

        let mut parts = statm_content.split_whitespace();
        let _size = parts.next();
        let resident_pages: u64 = match parts.next().and_then(|p| p.parse().ok()) {
            Some(p) => p,
            None => continue,
        };

        let rss_mb = resident_pages_to_mb(resident_pages, page_size);
        if rss_mb < 20 {
            // Ignore processes using less than 20MB to reduce noise and payload size
            continue;
        }

        let comm_path = pid_path.join("comm");
        let proc_name = fs::read_to_string(&comm_path)
            .map(|s| s.trim().to_string())
            .unwrap_or_else(|_| "unknown".to_string());

        let percent = if total_ram_mb > 0 {
            ((rss_mb as f32 / total_ram_mb as f32) * 1000.0).round() / 10.0
        } else {
            0.0
        };

        tasks.push(ProcessTask {
            pid,
            name: proc_name,
            rss_mb,
            percent,
        });
    }

    // Sort descending by RSS
    tasks.sort_by_key(|a| std::cmp::Reverse(a.rss_mb));
    if tasks.len() > limit {
        tasks.truncate(limit);
    }

    tasks
}

/// Terminates a process by PID with safety checks against system components
pub async fn kill_process(params: &serde_json::Value) -> Result<String, String> {
    let pid = parse_target_pid(params)?;

    let force = params
        .get("force")
        .or_else(|| params.get("params").and_then(|p| p.get("force")))
        .and_then(|v| v.as_bool())
        .unwrap_or(false);

    if pid <= 2 {
        return Err("Cannot terminate init or kernel tasks (PID <= 2)".to_string());
    }

    if pid as u32 == std::process::id() {
        return Err("Refusing to terminate mconnect daemon itself".to_string());
    }

    let comm_path = Path::new("/proc").join(pid.to_string()).join("comm");
    let proc_name = fs::read_to_string(&comm_path)
        .map(|s| s.trim().to_string())
        .unwrap_or_else(|_| "unknown".to_string());

    if is_protected_component(&proc_name) {
        warn!(pid = pid, process = %proc_name, "Blocked kill attempt on protected system component");
        return Err(format!(
            "Refusing to terminate critical system component: '{}'",
            proc_name
        ));
    }

    info!(pid = pid, process = %proc_name, force = force, "Terminating process");

    let signal = if force { libc::SIGKILL } else { libc::SIGTERM };
    // SAFETY: `pid` is validated to be strictly positive (> 2 and <= i32::MAX) and `signal`
    // is a valid POSIX signal constant (`SIGTERM` or `SIGKILL`).
    let rc = unsafe { libc::kill(pid as libc::pid_t, signal) };

    if rc == 0 {
        Ok(format!("Terminated process {} ({})", pid, proc_name))
    } else {
        let err = std::io::Error::last_os_error();
        let detail = match err.raw_os_error() {
            Some(libc::ESRCH) => "process not found".to_string(),
            Some(libc::EPERM) => "permission denied".to_string(),
            _ => err.to_string(),
        };
        Err(format!("kill failed for PID {}: {}", pid, detail))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_resident_pages_to_mb() {
        assert_eq!(resident_pages_to_mb(10_000, 4096), 39);
        assert_eq!(resident_pages_to_mb(10_000, 16_384), 156);
        assert_eq!(resident_pages_to_mb(0, 4096), 0);
        // Must not panic on overflow
        let _ = resident_pages_to_mb(u64::MAX, 16_384);
    }

    #[test]
    fn test_page_size_bytes_is_sane() {
        let ps = page_size_bytes();
        assert!(ps >= 4096);
        assert!(ps.is_power_of_two());
    }

    #[test]
    fn test_is_protected_component() {
        for name in [
            "systemd",
            "mconnect",
            "niri",
            "sway",
            "hyprland",
            "kwin_wayland",
            "gnome-shell",
            "Xorg",
            "xorg",
            "Xwayland",
            "xwayland",
            "waybar",
            "dms",
            "quickshell",
            "pipewire",
            "pipewire-pulse",
            "wireplumber",
            "pulseaudio",
            "dbus-daemon",
            "dbus-broker",
            "polkitd",
            "login",
            "agetty",
            "init",
        ] {
            assert!(is_protected_component(name), "expected {name} to be protected");
        }

        for allowed in ["firefox", "discord", "alacritty", "python3"] {
            assert!(!is_protected_component(allowed), "expected {allowed} to be allowed");
        }
    }

    #[test]
    fn test_parse_target_pid_rejects_negative_and_overflow() {
        assert_eq!(parse_target_pid(&serde_json::json!({ "pid": 1234 })).unwrap(), 1234);
        assert_eq!(parse_target_pid(&serde_json::json!({ "pid": "5678" })).unwrap(), 5678);
        assert_eq!(
            parse_target_pid(&serde_json::json!({ "params": { "pid": 42 } })).unwrap(),
            42
        );

        for bad in [
            serde_json::json!({}),
            serde_json::json!({ "pid": -1 }),
            serde_json::json!({ "pid": 0 }),
            serde_json::json!({ "pid": "-1" }),
            serde_json::json!({ "pid": (i32::MAX as u64) + 1 }),
            serde_json::json!({ "pid": "not-a-pid" }),
        ] {
            assert!(parse_target_pid(&bad).is_err(), "expected error for {bad}");
        }
    }

    #[test]
    fn test_get_top_ram_processes() {
        let list = get_top_ram_processes(5, 16384);
        assert!(!list.is_empty(), "Should find running processes");
        for task in &list {
            assert!(task.pid > 0);
            assert!(task.rss_mb > 0);
            assert!(!task.name.is_empty());
        }
        // Verify sorted descending
        for i in 1..list.len() {
            assert!(list[i - 1].rss_mb >= list[i].rss_mb);
        }
    }

    #[tokio::test]
    async fn test_safety_checks_against_killing_critical() {
        let params = serde_json::json!({ "pid": 1 });
        let res = kill_process(&params).await;
        assert!(res.is_err());
        assert!(res.unwrap_err().contains("PID <= 2"));

        let my_pid = std::process::id();
        let params_self = serde_json::json!({ "pid": my_pid });
        let res_self = kill_process(&params_self).await;
        assert!(res_self.is_err());
        assert!(res_self.unwrap_err().contains("mconnect"));
    }

    #[tokio::test]
    async fn test_kill_process_terminates_dummy_child_and_reports_esrch() {
        let mut child = tokio::process::Command::new("sleep")
            .arg("30")
            .spawn()
            .expect("spawn sleep");
        let pid = child.id().expect("child pid");

        let res = kill_process(&serde_json::json!({ "pid": pid })).await;
        assert!(res.is_ok(), "expected kill success, got {res:?}");

        let status = tokio::time::timeout(std::time::Duration::from_secs(2), child.wait())
            .await
            .expect("child should exit after SIGTERM")
            .expect("wait should succeed");
        assert!(!status.success());

        // Subsequent kill on exited PID should report process not found (ESRCH)
        let res_again = kill_process(&serde_json::json!({ "pid": pid })).await;
        assert!(res_again.is_err());
        assert!(res_again.unwrap_err().contains("process not found"));
    }
}

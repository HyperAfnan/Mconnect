use serde::{Deserialize, Serialize};
use std::fs;
use std::path::Path;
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
    "waybar",
    "pipewire",
    "pipewire-pulse",
    "wireplumber",
    "dbus-daemon",
    "dbus-broker",
    "polkitd",
    "login",
    "agetty",
    "init",
];

/// Collects top RAM consuming processes from /proc
pub fn get_top_ram_processes(limit: usize, total_ram_mb: u64) -> Vec<ProcessTask> {
    let proc_dir = match fs::read_dir("/proc") {
        Ok(d) => d,
        Err(e) => {
            warn!("Failed to read /proc: {}", e);
            return Vec::new();
        }
    };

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

        // Assume standard 4KB pages: pages * 4 / 1024 = MB
        let rss_mb = (resident_pages * 4) / 1024;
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
    let pid_val = params
        .get("pid")
        .or_else(|| params.get("params").and_then(|p| p.get("pid")));

    let pid = pid_val
        .and_then(|v| {
            v.as_u64()
                .or_else(|| v.as_i64().map(|i| i as u64))
                .or_else(|| v.as_str().and_then(|s| s.parse().ok()))
        })
        .ok_or_else(|| "Missing required parameter 'pid'".to_string())? as u32;

    let force = params
        .get("force")
        .or_else(|| params.get("params").and_then(|p| p.get("force")))
        .and_then(|v| v.as_bool())
        .unwrap_or(false);

    if pid <= 2 {
        return Err("Cannot terminate init or kernel tasks (PID <= 2)".to_string());
    }

    if pid == std::process::id() {
        return Err("Refusing to terminate mconnect daemon itself".to_string());
    }

    let comm_path = Path::new("/proc").join(pid.to_string()).join("comm");
    let proc_name = fs::read_to_string(&comm_path)
        .map(|s| s.trim().to_string())
        .unwrap_or_else(|_| "unknown".to_string());

    if CRITICAL_COMPONENTS.contains(&proc_name.as_str()) {
        warn!(pid = pid, process = %proc_name, "Blocked kill attempt on protected system component");
        return Err(format!(
            "Refusing to terminate critical system component: '{}'",
            proc_name
        ));
    }

    info!(pid = pid, process = %proc_name, force = force, "Terminating process");

    let signal = if force { "-9" } else { "-15" };
    let output = std::process::Command::new("kill")
        .arg(signal)
        .arg(pid.to_string())
        .output()
        .map_err(|e| format!("Failed to invoke kill command: {}", e))?;

    if output.status.success() {
        Ok(format!("Terminated process {} ({})", pid, proc_name))
    } else {
        let err_msg = String::from_utf8_lossy(&output.stderr);
        Err(format!("kill failed for PID {}: {}", pid, err_msg.trim()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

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
}

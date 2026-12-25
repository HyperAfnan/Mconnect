use serde::Deserialize;
use std::fs;
use std::path::{Path, PathBuf};
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::UnixStream;
use tracing::{debug, trace};

const NIRI_IPC_TIMEOUT: Duration = Duration::from_millis(250);

#[derive(Debug, Clone, Deserialize, PartialEq, Eq)]
pub struct WindowInfo {
    #[serde(default)]
    pub app_id: Option<String>,
    #[serde(default)]
    pub pid: Option<u32>,
    #[serde(default)]
    pub is_focused: bool,
}

/// Checks whether any of the given desktop app IDs currently has an open window.
///
/// Primary detection queries Niri's Unix socket IPC (`"Windows"`). When Niri
/// answers authoritatively, `/proc` fallback is skipped so a background/tray
/// process with no open window does not falsely suppress notifications.
/// If no Niri socket is reachable, falls back to checking `/proc/<pid>/comm`
/// and `argv[0]` basename (handling AppImage names like `zapfast.appimage`).
///
/// Fails open (returns `false`) on detection errors so messages are never
/// silently dropped.
pub async fn is_desktop_app_open(desktop_app_ids: &[String]) -> bool {
    if desktop_app_ids.is_empty() {
        return false;
    }

    if let Some(windows) = query_niri_windows().await {
        let matched = matches_desktop_app(&windows, desktop_app_ids);
        trace!(
            window_count = windows.len(),
            matched = matched,
            ?desktop_app_ids,
            "Evaluated desktop context via Niri IPC"
        );
        return matched;
    }

    let targets = desktop_app_ids.to_vec();
    tokio::task::spawn_blocking(move || is_process_running_for_app_ids(&targets))
        .await
        .unwrap_or(false)
}

fn candidate_niri_sockets() -> Vec<PathBuf> {
    let mut candidates = Vec::new();

    if let Ok(sock) = std::env::var("NIRI_SOCKET") {
        let trimmed = sock.trim();
        if !trimmed.is_empty() {
            candidates.push(PathBuf::from(trimmed));
        }
    }

    // Handle compositor restart after mconnect started (stale NIRI_SOCKET env var).
    let runtime_dir = crate::runtime_state::resolve_secure_runtime_dir();
    if let Ok(entries) = fs::read_dir(&runtime_dir) {
        let mut discovered: Vec<(std::time::SystemTime, PathBuf)> = entries
            .flatten()
            .filter_map(|entry| {
                let name = entry.file_name();
                let name_str = name.to_string_lossy();
                if name_str.starts_with("niri.") && name_str.ends_with(".sock") {
                    let path = entry.path();
                    if candidates.contains(&path) {
                        return None;
                    }
                    let mtime = entry
                        .metadata()
                        .and_then(|m| m.modified())
                        .unwrap_or(std::time::UNIX_EPOCH);
                    Some((mtime, path))
                } else {
                    None
                }
            })
            .collect();

        discovered.sort_by(|a, b| b.0.cmp(&a.0));
        candidates.extend(discovered.into_iter().map(|(_, p)| p));
    }

    candidates
}

async fn query_niri_windows() -> Option<Vec<WindowInfo>> {
    for sock_path in candidate_niri_sockets() {
        match tokio::time::timeout(NIRI_IPC_TIMEOUT, query_niri_socket(&sock_path)).await {
            Ok(Ok(windows)) => return Some(windows),
            Ok(Err(e)) => {
                debug!(socket = %sock_path.display(), error = %e, "Niri IPC query failed");
            }
            Err(_) => {
                debug!(socket = %sock_path.display(), "Niri IPC query timed out");
            }
        }
    }
    None
}

async fn query_niri_socket(sock_path: &Path) -> Result<Vec<WindowInfo>, String> {
    let mut stream = UnixStream::connect(sock_path)
        .await
        .map_err(|e| format!("connect failed: {e}"))?;

    stream
        .write_all(b"\"Windows\"\n")
        .await
        .map_err(|e| format!("write failed: {e}"))?;
    stream
        .flush()
        .await
        .map_err(|e| format!("flush failed: {e}"))?;

    let mut reader = BufReader::new(stream);
    let mut line = String::new();
    let bytes = reader
        .read_line(&mut line)
        .await
        .map_err(|e| format!("read failed: {e}"))?;

    if bytes == 0 {
        return Err("empty response from Niri IPC".to_string());
    }

    parse_niri_windows_response(&line)
}

pub fn parse_niri_windows_response(raw: &str) -> Result<Vec<WindowInfo>, String> {
    let value: serde_json::Value =
        serde_json::from_str(raw).map_err(|e| format!("invalid JSON: {e}"))?;

    let windows_val = value
        .get("Ok")
        .and_then(|ok| ok.get("Windows"))
        .ok_or_else(|| "missing Ok.Windows in Niri response".to_string())?;

    serde_json::from_value(windows_val.clone()).map_err(|e| format!("invalid window list: {e}"))
}

pub fn matches_desktop_app(windows: &[WindowInfo], desktop_app_ids: &[String]) -> bool {
    windows.iter().any(|win| {
        let Some(ref app_id) = win.app_id else {
            return false;
        };
        desktop_app_ids
            .iter()
            .any(|target| app_id.eq_ignore_ascii_case(target))
    })
}

fn is_process_running_for_app_ids(desktop_app_ids: &[String]) -> bool {
    let proc_dir = match fs::read_dir("/proc") {
        Ok(d) => d,
        Err(_) => return false,
    };

    for entry in proc_dir.flatten() {
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        if !name_str.chars().all(|c| c.is_ascii_digit()) {
            continue;
        }

        let pid_path = entry.path();
        let comm = fs::read_to_string(pid_path.join("comm")).unwrap_or_default();
        let cmdline_bytes = fs::read(pid_path.join("cmdline")).unwrap_or_default();
        let argv0 = extract_argv0(&cmdline_bytes);

        if desktop_app_ids
            .iter()
            .any(|target| matches_proc_identity(comm.trim(), argv0, target))
        {
            return true;
        }
    }

    false
}

fn extract_argv0(cmdline_bytes: &[u8]) -> &str {
    let end = cmdline_bytes
        .iter()
        .position(|&b| b == 0)
        .unwrap_or(cmdline_bytes.len());
    std::str::from_utf8(&cmdline_bytes[..end]).unwrap_or("")
}

pub fn matches_proc_identity(comm: &str, argv0: &str, target: &str) -> bool {
    let target_norm = strip_appimage_suffix(target.trim());
    if target_norm.is_empty() {
        return false;
    }

    if !comm.is_empty() && strip_appimage_suffix(comm).eq_ignore_ascii_case(target_norm) {
        return true;
    }

    if !argv0.is_empty() {
        let basename = Path::new(argv0)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(argv0);
        if strip_appimage_suffix(basename).eq_ignore_ascii_case(target_norm) {
            return true;
        }
    }

    false
}

fn strip_appimage_suffix(name: &str) -> &str {
    if name.len() > ".appimage".len()
        && name[name.len() - ".appimage".len()..].eq_ignore_ascii_case(".appimage")
    {
        &name[..name.len() - ".appimage".len()]
    } else {
        name
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_parse_niri_windows_response_valid() {
        let raw = r#"{"Ok":{"Windows":[{"id":150,"title":"ZapFast","app_id":"zapfast","pid":252131,"is_focused":false},{"id":152,"title":"Zen","app_id":"zen","pid":359464,"is_focused":true}]}}"#;
        let windows = parse_niri_windows_response(raw).expect("Should parse valid Niri response");
        assert_eq!(windows.len(), 2);
        assert_eq!(windows[0].app_id.as_deref(), Some("zapfast"));
        assert_eq!(windows[0].pid, Some(252131));
        assert!(!windows[0].is_focused);
        assert!(windows[1].is_focused);
    }

    #[test]
    fn test_parse_niri_windows_response_errors() {
        assert!(parse_niri_windows_response(r#"{"Err":"nope"}"#).is_err());
        assert!(parse_niri_windows_response("not json").is_err());
    }

    #[test]
    fn test_matches_desktop_app_case_insensitive_exact() {
        let windows = vec![
            WindowInfo {
                app_id: Some("ZapFast".to_string()),
                pid: Some(1),
                is_focused: false,
            },
            WindowInfo {
                app_id: None,
                pid: Some(2),
                is_focused: false,
            },
        ];

        assert!(matches_desktop_app(&windows, &["zapfast".to_string()]));
        assert!(!matches_desktop_app(&windows, &["zap".to_string()]));
        assert!(!matches_desktop_app(&windows, &["discord".to_string()]));
        assert!(!matches_desktop_app(&[], &["zapfast".to_string()]));
    }

    #[test]
    fn test_matches_proc_identity_appimage_and_false_positive_rejection() {
        // Real ZapFast AppImage process: comm is "AppRun", argv[0] is zapfast.appimage
        assert!(matches_proc_identity(
            "AppRun",
            "/home/afnan/AppImages/zapfast.appimage",
            "zapfast"
        ));
        assert!(matches_proc_identity(
            "AppRun",
            "/home/afnan/AppImages/ZapFast.AppImage",
            "zapfast"
        ));
        // Native binary match via comm
        assert!(matches_proc_identity("zapfast", "/usr/bin/zapfast", "zapfast"));
        // Unrelated command referencing zapfast only in arguments must not match
        let grep_cmdline = b"grep\0zapfast\0";
        assert!(!matches_proc_identity(
            "grep",
            extract_argv0(grep_cmdline),
            "zapfast"
        ));
        // Partial name must not match
        assert!(!matches_proc_identity("zapfast-cli", "/usr/bin/zapfast-cli", "zapfast"));
    }
}

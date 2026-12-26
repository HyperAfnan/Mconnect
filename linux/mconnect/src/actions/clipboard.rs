use crate::protocol::WireMessage;
use serde_json::json;
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::path::PathBuf;
use std::process::Stdio;
use std::sync::Arc;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{UnixListener, UnixStream};
use tokio::process::Command;
use tokio::sync::{broadcast, Mutex};
use tracing::{debug, error, info, warn};

#[derive(Debug)]
struct ClipboardState {
    last_set_hash: u64,
    suppress_until: Instant,
    last_desktop_hash: u64,
    last_desktop_text: String,
    event_tx: Option<broadcast::Sender<WireMessage>>,
}

impl Default for ClipboardState {
    fn default() -> Self {
        Self {
            last_set_hash: 0,
            suppress_until: Instant::now(),
            last_desktop_hash: 0,
            last_desktop_text: String::new(),
            event_tx: None,
        }
    }
}

/// Owns clipboard echo-suppression and last-text state (no global singleton).
#[derive(Debug, Default)]
pub struct ClipboardService {
    state: Mutex<ClipboardState>,
}

impl ClipboardService {
    pub fn new() -> Self {
        Self::default()
    }

    pub async fn set_event_broadcaster(&self, tx: broadcast::Sender<WireMessage>) {
        let mut state = self.state.lock().await;
        state.event_tx = Some(tx);
    }

    /// Sets the desktop clipboard contents using Wayland (`wl-copy`) or X11 (`xclip`).
    /// Enforces `max_size_bytes` on the UTF-8 payload before updating state or spawning utilities.
    /// Records hash and a 2000ms suppression window to prevent echo ping-pong.
    pub async fn set_clipboard_with_limit(
        &self,
        params: &serde_json::Value,
        max_size_bytes: usize,
        runtime: &crate::runtime_state::RuntimeState,
    ) -> Result<String, String> {
        let text = params
            .get("text")
            .and_then(|v| v.as_str())
            .or_else(|| {
                params
                    .get("params")
                    .and_then(|p| p.get("text"))
                    .and_then(|v| v.as_str())
            })
            .ok_or_else(|| "Missing 'text' parameter in clipboard_set".to_string())?;

        if text.len() > max_size_bytes {
            return Err(format!(
                "Clipboard payload exceeds maximum size ({} > {} bytes)",
                text.len(),
                max_size_bytes
            ));
        }

        let text_hash = compute_hash(text);

        // Record echo suppression window before invoking clipboard utility
        {
            let mut state = self.state.lock().await;
            state.last_set_hash = text_hash;
            state.suppress_until = Instant::now() + Duration::from_millis(2000);
            state.last_desktop_hash = text_hash;
            state.last_desktop_text = text.to_string();
        }
        runtime.set_clipboard_snippet(text.to_string());

        // Try wl-copy first (Wayland standard)
        if is_command_available("wl-copy").await {
            run_clipboard_setter("wl-copy", &[], text, CLIPBOARD_UTIL_TIMEOUT).await?;
            info!(chars = text.len(), "Updated desktop clipboard via wl-copy");
            return Ok(format!("Clipboard set ({} chars)", text.len()));
        }

        // Fallback to xclip (X11)
        if is_command_available("xclip").await {
            run_clipboard_setter(
                "xclip",
                &["-selection", "clipboard"],
                text,
                CLIPBOARD_UTIL_TIMEOUT,
            )
            .await?;
            info!(chars = text.len(), "Updated desktop clipboard via xclip");
            return Ok(format!("Clipboard set ({} chars)", text.len()));
        }

        Err("Neither wl-copy nor xclip is available on host system".to_string())
    }

    pub async fn get_clipboard_data(&self) -> Result<serde_json::Value, String> {
        if is_command_available("wl-paste").await {
            if is_current_clipboard_sensitive().await {
                return Err("Clipboard contains sensitive data (e.g. password manager)".to_string());
            }
            let output = tokio::time::timeout(
                Duration::from_millis(800),
                Command::new("wl-paste").arg("-n").output(),
            )
            .await
            .map_err(|_| "Timeout reading clipboard from wl-paste".to_string())?
            .map_err(|e| format!("Failed to execute wl-paste: {e}"))?;

            if output.status.success() {
                let text = String::from_utf8_lossy(&output.stdout).to_string();
                let now = SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .unwrap_or_default()
                    .as_millis() as u64;
                return Ok(json!({ "text": text, "timestamp": now }));
            }
        }
        if is_command_available("xclip").await {
            let output = tokio::time::timeout(
                Duration::from_millis(800),
                Command::new("xclip").args(["-selection", "clipboard", "-o"]).output(),
            )
            .await
            .map_err(|_| "Timeout reading clipboard from xclip".to_string())?
            .map_err(|e| format!("Failed to execute xclip: {e}"))?;

            if output.status.success() {
                let text = String::from_utf8_lossy(&output.stdout).to_string();
                let now = SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .unwrap_or_default()
                    .as_millis() as u64;
                return Ok(json!({ "text": text, "timestamp": now }));
            }
        }

        let state = self.state.lock().await;
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_millis() as u64;
        Ok(json!({ "text": state.last_desktop_text, "timestamp": now }))
    }

    pub async fn get_clipboard(&self) -> Result<String, String> {
        self.get_clipboard_data().await.map(|v| v.to_string())
    }

    /// Supervises `wl-paste --watch` and receives clipboard changes over UDS.
    pub async fn run_supervisor(
        self: Arc<Self>,
        event_tx: broadcast::Sender<WireMessage>,
        runtime: crate::runtime_state::RuntimeState,
        max_size_bytes: usize,
    ) {
        self.set_event_broadcaster(event_tx.clone()).await;

        let sock_path = get_socket_path();
        if sock_path.exists() {
            #[cfg(unix)]
            {
                if let Ok(meta) = std::fs::symlink_metadata(&sock_path) {
                    if meta.file_type().is_symlink() {
                        warn!(path = %sock_path.display(), "Refusing to remove symlink at clipboard socket path");
                        return;
                    }
                }
            }
            let _ = std::fs::remove_file(&sock_path);
        }

        let listener = match UnixListener::bind(&sock_path) {
            Ok(l) => {
                #[cfg(unix)]
                {
                    use std::os::unix::fs::PermissionsExt;
                    let _ = std::fs::set_permissions(&sock_path, std::fs::Permissions::from_mode(0o600));
                }
                l
            }
            Err(e) => {
                warn!(error = %e, path = %sock_path.display(), "Failed to bind clipboard Unix domain socket");
                return;
            }
        };

        info!(socket = %sock_path.display(), "Clipboard supervisor listening on Unix domain socket");

        #[allow(unused_variables)]
        let watcher_child = if is_command_available("wl-paste").await {
            let current_exe = std::env::current_exe().unwrap_or_else(|_| PathBuf::from("mconnect"));
            let current_exe_str = current_exe.to_string_lossy().to_string();
            let max_bytes_str = max_size_bytes.to_string();
            match Command::new("wl-paste")
                .args([
                    "--watch",
                    &current_exe_str,
                    "clip-hook",
                    "--max-bytes",
                    &max_bytes_str,
                ])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
            {
                Ok(child) => {
                    info!(exe = %current_exe_str, "Supervising wl-paste clipboard watcher");
                    Some(child)
                }
                Err(e) => {
                    warn!(error = %e, "Could not spawn wl-paste --watch watcher");
                    None
                }
            }
        } else {
            debug!("wl-paste not found on host; passive clipboard mode active");
            None
        };

        loop {
            match listener.accept().await {
                Ok((mut socket, _)) => {
                    let tx = event_tx.clone();
                    let svc = Arc::clone(&self);
                    let rt = runtime.clone();
                    tokio::spawn(async move {
                        if tx.receiver_count() == 0 {
                            debug!("Ignoring desktop clipboard hook event with 0 connected clients");
                            return;
                        }
                        let mut buffer = Vec::new();
                        let mut take = (&mut socket).take(max_size_bytes as u64 + 1);
                        if let Err(e) = take.read_to_end(&mut buffer).await {
                            warn!(error = %e, "Error reading from clipboard hook socket");
                            return;
                        }
                        if buffer.is_empty() || buffer.len() > max_size_bytes {
                            return;
                        }
                        let Ok(text) = String::from_utf8(buffer) else {
                            return;
                        };
                        if tx.receiver_count() == 0 {
                            return;
                        }
                        let hash = compute_hash(&text);
                        let now = Instant::now();
                        {
                            let mut state = svc.state.lock().await;
                            if (state.last_set_hash == hash && now < state.suppress_until)
                                || state.last_desktop_hash == hash
                            {
                                debug!(hash = hash, "Suppressing clipboard echo reflection");
                                return;
                            }
                            state.last_desktop_hash = hash;
                            state.last_desktop_text = text.clone();
                        }
                        rt.set_clipboard_snippet(text.clone());
                        let unix_ms = SystemTime::now()
                            .duration_since(UNIX_EPOCH)
                            .unwrap_or_default()
                            .as_millis() as u64;
                        info!(chars = text.len(), "Broadcasting desktop clipboard change to clients");
                        let msg = WireMessage::event(
                            "clipboard_update",
                            json!({
                                "text": text,
                                "timestamp": unix_ms,
                            }),
                        );
                        let _ = tx.send(msg);
                    });
                }
                Err(e) => {
                    error!(error = %e, "Error accepting connection on clipboard socket");
                    tokio::time::sleep(Duration::from_millis(200)).await;
                }
            }
        }
        #[allow(unreachable_code)]
        if let Some(mut child) = watcher_child {
            let _ = child.kill().await;
        }
    }
}

pub fn compute_hash(s: &str) -> u64 {
    let mut hasher = DefaultHasher::new();
    s.hash(&mut hasher);
    hasher.finish()
}

pub fn get_socket_path() -> PathBuf {
    crate::runtime_state::resolve_secure_runtime_dir().join("mconnect-clipboard.sock")
}

pub const DEFAULT_MAX_CLIPBOARD_BYTES: usize = 1_048_576; // 1 MiB
const CLIPBOARD_UTIL_TIMEOUT: Duration = Duration::from_secs(2);

async fn run_clipboard_setter(
    cmd: &str,
    args: &[&str],
    text: &str,
    timeout: Duration,
) -> Result<(), String> {
    let mut child = Command::new(cmd)
        .args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn {cmd}: {e}"))?;

    let mut stdin = child.stdin.take();
    let write_and_wait = async {
        if let Some(mut pipe) = stdin.take() {
            pipe.write_all(text.as_bytes()).await?;
            pipe.flush().await?;
            drop(pipe);
        }
        child.wait().await
    };

    match tokio::time::timeout(timeout, write_and_wait).await {
        Ok(Ok(status)) => {
            if status.success() {
                Ok(())
            } else {
                Err(format!("{cmd} exited with status {status}"))
            }
        }
        Ok(Err(e)) => Err(format!("Failed writing to {cmd}: {e}")),
        Err(_) => {
            let _ = child.kill().await;
            let _ = child.wait().await;
            Err(format!("Timed out updating clipboard via {cmd}"))
        }
    }
}

/// Helper to determine if a set of MIME types contains password manager hints.
pub fn is_sensitive_mime_types(types: &str) -> bool {
    for line in types.lines() {
        let trimmed = line.trim();
        if trimmed.contains("passwordManagerHint")
            || trimmed == "text/x-moz-password"
            || trimmed == "application/x-secret"
        {
            return true;
        }
    }
    false
}

/// Helper to check if the current Wayland selection has sensitive password MIME hints.
pub async fn is_current_clipboard_sensitive() -> bool {
    let result = tokio::time::timeout(
        CLIPBOARD_UTIL_TIMEOUT,
        Command::new("wl-paste").arg("--list-types").output(),
    )
    .await;
    if let Ok(Ok(output)) = result {
        if output.status.success() {
            let types = String::from_utf8_lossy(&output.stdout);
            return is_sensitive_mime_types(&types);
        }
    }
    false
}

async fn read_bounded_bytes<R: AsyncReadExt + Unpin>(
    reader: &mut R,
    max_size_bytes: usize,
) -> std::io::Result<Option<Vec<u8>>> {
    let mut buffer = Vec::new();
    let mut take = reader.take(max_size_bytes.saturating_add(1) as u64);
    take.read_to_end(&mut buffer).await?;
    if buffer.is_empty() || buffer.len() > max_size_bytes {
        return Ok(None);
    }
    Ok(Some(buffer))
}

/// Client hook: executed by `wl-paste --watch mconnect clip-hook --max-bytes <N>`.
/// Reads stdin up to `max_size_bytes` and streams it to the running daemon's Unix Domain Socket.
pub async fn send_clip_hook_with_limit(
    max_size_bytes: usize,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let sock_path = get_socket_path();
    if !sock_path.exists() {
        return Ok(());
    }

    if is_current_clipboard_sensitive().await {
        tracing::debug!("Skipping clipboard sync: sensitive password manager MIME type detected");
        return Ok(());
    }

    let mut stdin = tokio::io::stdin();
    let Some(bytes) = read_bounded_bytes(&mut stdin, max_size_bytes).await? else {
        tracing::debug!(
            max_size_bytes = max_size_bytes,
            "Skipping clipboard hook payload (empty or exceeds configured max size)"
        );
        return Ok(());
    };

    let mut stream = UnixStream::connect(&sock_path).await?;
    stream.write_all(&bytes).await?;
    stream.shutdown().await?;
    Ok(())
}

async fn is_command_available(cmd: &str) -> bool {
    Command::new("which")
        .arg(cmd)
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .await
        .map(|s| s.success())
        .unwrap_or(false)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_compute_hash_consistency() {
        let h1 = compute_hash("Hello MConnect");
        let h2 = compute_hash("Hello MConnect");
        let h3 = compute_hash("Different string");

        assert_eq!(h1, h2);
        assert_ne!(h1, h3);
    }

    #[tokio::test]
    async fn test_echo_suppression_logic() {
        let text = "Test clipboard payload";
        let hash = compute_hash(text);

        let mut state = ClipboardState::default();
        state.last_set_hash = hash;
        state.suppress_until = Instant::now() + Duration::from_millis(500);

        let now = Instant::now();
        let is_suppressed = (state.last_set_hash == hash && now < state.suppress_until)
            || state.last_desktop_hash == hash;

        assert!(is_suppressed, "Incoming echo must be suppressed during cooldown window");

        // After cooldown
        let later = Instant::now() + Duration::from_millis(600);
        let is_suppressed_later = (state.last_set_hash == hash && later < state.suppress_until)
            || state.last_desktop_hash == hash;

        assert!(!is_suppressed_later, "After cooldown window, suppression expires");
    }

    #[test]
    fn test_sensitive_mime_types_detection() {
        let normal_mime = "text/plain\ntext/plain;charset=utf-8\n";
        assert!(!is_sensitive_mime_types(normal_mime));

        let kde_password_mime = "text/plain\nx-kde-passwordManagerHint\n";
        assert!(is_sensitive_mime_types(kde_password_mime));

        let moz_password_mime = "text/plain\ntext/x-moz-password\n";
        assert!(is_sensitive_mime_types(moz_password_mime));

        let generic_secret_mime = "application/x-secret\n";
        assert!(is_sensitive_mime_types(generic_secret_mime));
    }

    #[tokio::test]
    async fn test_set_clipboard_with_limit_rejects_oversized() {
        let params = json!({
            "text": "a".repeat(129),
        });
        let svc = ClipboardService::new();
        let rt = crate::runtime_state::RuntimeState::new();
        let err = svc
            .set_clipboard_with_limit(&params, 128, &rt)
            .await
            .expect_err("payload over limit must be rejected");
        assert!(err.contains("129 > 128 bytes"), "unexpected error: {err}");
    }

    #[tokio::test]
    async fn test_read_bounded_bytes_enforces_limit() {
        let mut ok_reader = std::io::Cursor::new(b"hello".to_vec());
        assert_eq!(
            read_bounded_bytes(&mut ok_reader, 5).await.unwrap(),
            Some(b"hello".to_vec())
        );

        let mut too_big = std::io::Cursor::new(b"hello!".to_vec());
        assert_eq!(read_bounded_bytes(&mut too_big, 5).await.unwrap(), None);

        let mut empty = std::io::Cursor::new(Vec::<u8>::new());
        assert_eq!(read_bounded_bytes(&mut empty, 5).await.unwrap(), None);
    }

    #[tokio::test]
    async fn test_clipboard_setter_times_out_and_kills_child() {
        let start = Instant::now();
        let err = run_clipboard_setter("sleep", &["10"], "test", Duration::from_millis(120))
            .await
            .expect_err("hanging clipboard setter must time out");
        assert!(err.contains("Timed out"), "unexpected error: {err}");
        assert!(start.elapsed() < Duration::from_secs(2));
    }
}

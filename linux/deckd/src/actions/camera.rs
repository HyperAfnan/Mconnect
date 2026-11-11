use std::fs;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, LazyLock};
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpListener;
use tokio::process::{Child, Command};
use tokio::sync::{broadcast, Mutex};
use tokio::task::JoinHandle;
use tracing::{error, info, warn};
use uuid::Uuid;

use crate::protocol::WireMessage;

pub const DEFAULT_CAMERA_PORT: u16 = 8766;
pub const DEFAULT_CAMERA_DEVICE: &str = "/dev/video10";
pub const DEFAULT_RESOLUTION: &str = "1920x1080";
pub const DEFAULT_FPS: u32 = 30;

pub static CAMERA_TLS_ACCEPTOR: LazyLock<std::sync::Mutex<Option<tokio_rustls::TlsAcceptor>>> =
    LazyLock::new(|| std::sync::Mutex::new(None));

pub fn set_camera_tls_acceptor(acceptor: Option<tokio_rustls::TlsAcceptor>) {
    let mut lock = CAMERA_TLS_ACCEPTOR.lock().unwrap();
    *lock = acceptor;
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CameraState {
    pub is_active: bool,
    pub v4l2_device: String,
    pub device_label: String,
    pub resolution: String,
    pub fps: u32,
    pub stream_port: u16,
    pub session_token: Option<String>,
    pub lens: String,
    pub torch_on: bool,
    pub zoom_ratio: f32,
}

impl Default for CameraState {
    fn default() -> Self {
        let (device, label) = detect_virtual_camera_device();
        Self {
            is_active: false,
            v4l2_device: device,
            device_label: label,
            resolution: DEFAULT_RESOLUTION.to_string(),
            fps: DEFAULT_FPS,
            stream_port: DEFAULT_CAMERA_PORT,
            session_token: None,
            lens: "back".to_string(),
            torch_on: false,
            zoom_ratio: 1.0,
        }
    }
}

static CAMERA_STATE: LazyLock<Arc<Mutex<CameraState>>> =
    LazyLock::new(|| Arc::new(Mutex::new(CameraState::default())));

static ACTIVE_WORKER: LazyLock<Arc<Mutex<Option<CameraWorker>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

static EVENT_TX: LazyLock<Arc<Mutex<Option<broadcast::Sender<WireMessage>>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

pub static IS_CAMERA_ACTIVE: AtomicBool = AtomicBool::new(false);

struct CameraWorker {
    child: Child,
    listener_handle: JoinHandle<()>,
}

pub async fn set_event_broadcaster(tx: broadcast::Sender<WireMessage>) {
    let mut lock = EVENT_TX.lock().await;
    *lock = Some(tx);
}

pub async fn broadcast_camera_state() {
    let state = {
        let lock = CAMERA_STATE.lock().await;
        lock.clone()
    };

    let maybe_tx = {
        let lock = EVENT_TX.lock().await;
        lock.clone()
    };

    if let Some(tx) = maybe_tx {
        let msg = WireMessage {
            msg_type: "event".to_string(),
            id: None,
            payload: Some(serde_json::json!({
                "event_type": "camera_state",
                "data": state
            })),
        };
        let _ = tx.send(msg);
    }
}

/// Detects an available V4L2 virtual camera / loopback device node.
pub fn detect_virtual_camera_device() -> (String, String) {
    // 1. Check default /dev/video10
    if Path::new(DEFAULT_CAMERA_DEVICE).exists() {
        let label = read_device_name(DEFAULT_CAMERA_DEVICE)
            .unwrap_or_else(|| "Virtual Camera".to_string());
        return (DEFAULT_CAMERA_DEVICE.to_string(), label);
    }

    // 2. Scan /sys/class/video4linux/
    if let Ok(entries) = fs::read_dir("/sys/class/video4linux") {
        for entry in entries.flatten() {
            let path = entry.path();
            let name_path = path.join("name");
            if let Ok(name) = fs::read_to_string(name_path) {
                let trimmed = name.trim();
                let lower = trimmed.to_lowercase();
                if lower.contains("virtual") || lower.contains("loopback") {
                    let dev_node = format!("/dev/{}", entry.file_name().to_string_lossy());
                    return (dev_node, trimmed.to_string());
                }
            }
        }
    }

    (DEFAULT_CAMERA_DEVICE.to_string(), "Virtual Camera (Pending)".to_string())
}

fn read_device_name(dev_path: &str) -> Option<String> {
    let dev_name = Path::new(dev_path).file_name()?.to_str()?;
    let sys_name_path = PathBuf::from(format!("/sys/class/video4linux/{}/name", dev_name));
    fs::read_to_string(sys_name_path).ok().map(|s| s.trim().to_string())
}

/// Starts the camera ingestion pipeline and binds the video stream listener.
pub async fn start_camera(params: &serde_json::Value) -> Result<String, String> {
    let mut worker_lock = ACTIVE_WORKER.lock().await;
    let mut state_lock = CAMERA_STATE.lock().await;

    if worker_lock.is_some() && state_lock.is_active {
        info!("Camera ingestion already running, returning active session info");
        return serde_json::to_string(&*state_lock)
            .map_err(|e| format!("Serialization error: {}", e));
    }

    let resolution = params
        .get("resolution")
        .and_then(|v| v.as_str())
        .unwrap_or(DEFAULT_RESOLUTION);
    let fps = params
        .get("fps")
        .and_then(|v| v.as_u64())
        .unwrap_or(DEFAULT_FPS as u64) as u32;
    let port = params
        .get("port")
        .and_then(|v| v.as_u64())
        .unwrap_or(DEFAULT_CAMERA_PORT as u64) as u16;
    let preferred_dev = params
        .get("preferred_device")
        .and_then(|v| v.as_str());

    let (v4l2_device, label) = if let Some(p) = preferred_dev {
        (p.to_string(), read_device_name(p).unwrap_or_else(|| "Virtual Camera".to_string()))
    } else {
        detect_virtual_camera_device()
    };

    if !Path::new(&v4l2_device).exists() {
        warn!(device = %v4l2_device, "V4L2 virtual camera device does not exist");
        return Err(format!(
            "Device '{}' does not exist. Ensure v4l2loopback is loaded (modprobe v4l2loopback)",
            v4l2_device
        ));
    }

    // Generate cryptographically secure 128-bit random hex session token
    let session_token = generate_camera_session_token();

    info!(
        device = %v4l2_device,
        resolution = %resolution,
        fps = fps,
        port = port,
        "Spawning FFmpeg V4L2 ingestion pipeline"
    );

    // Spawn FFmpeg child process reading H.264 Annex B from pipe:0 and writing to v4l2loopback
    let mut child = Command::new("ffmpeg")
        .args([
            "-y",
            "-r",
            &fps.to_string(),
            "-f",
            "h264",
            "-fflags",
            "nobuffer",
            "-flags",
            "low_delay",
            "-i",
            "pipe:0",
            "-pix_fmt",
            "yuyv422",
            "-f",
            "v4l2",
            &v4l2_device,
        ])
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Failed to spawn ffmpeg: {}", e))?;

    let stdin = child.stdin.take().ok_or_else(|| "Failed to capture ffmpeg stdin".to_string())?;

    let listener = TcpListener::bind(("0.0.0.0", port))
        .await
        .map_err(|e| format!("Failed to bind camera streaming port {}: {}", port, e))?;

    let token_clone = session_token.clone();
    let listener_handle = tokio::spawn(async move {
        handle_video_ingest_connection(listener, stdin, token_clone).await;
    });

    state_lock.is_active = true;
    state_lock.v4l2_device = v4l2_device.clone();
    state_lock.device_label = label;
    state_lock.resolution = resolution.to_string();
    state_lock.fps = fps;
    state_lock.stream_port = port;
    state_lock.session_token = Some(session_token.clone());
    IS_CAMERA_ACTIVE.store(true, Ordering::SeqCst);
    crate::runtime_state::set_camera_active(true, v4l2_device.clone(), resolution.to_string(), fps);

    *worker_lock = Some(CameraWorker {
        child,
        listener_handle,
    });

    drop(state_lock);
    drop(worker_lock);

    broadcast_camera_state().await;

    let reply = serde_json::json!({
        "status": "ready",
        "stream_port": port,
        "session_token": session_token,
        "v4l2_device": v4l2_device
    });

    Ok(reply.to_string())
}

/// Helper to generate a cryptographically secure 128-bit random hex session token.
pub fn generate_camera_session_token() -> String {
    Uuid::new_v4().simple().to_string()
}

async fn handle_video_ingest_connection(
    listener: TcpListener,
    mut ffmpeg_stdin: tokio::process::ChildStdin,
    expected_token: String,
) {
    info!("Waiting for incoming camera video stream connection...");
    match listener.accept().await {
        Ok((socket, peer_addr)) => {
            if !crate::server::is_trusted_peer_ip(&peer_addr.ip()) {
                warn!(peer = %peer_addr, "Camera stream connection rejected: untrusted peer IP");
                return;
            }

            info!(peer = %peer_addr, "Camera stream connection received, negotiating stream...");

            let maybe_tls_acceptor = CAMERA_TLS_ACCEPTOR.lock().unwrap().clone();
            let stream: crate::server::MaybeTlsStream = if let Some(acceptor) = maybe_tls_acceptor {
                match acceptor.accept(socket).await {
                    Ok(tls_socket) => crate::server::MaybeTlsStream::Tls(tls_socket),
                    Err(e) => {
                        warn!(peer = %peer_addr, error = %e, "TLS handshake failed on camera video ingest socket");
                        return;
                    }
                }
            } else {
                crate::server::MaybeTlsStream::Plain(socket)
            };

            let (reader, mut writer) = tokio::io::split(stream);
            let mut buf_reader = BufReader::new(reader);

            let mut auth_line = String::new();
            match buf_reader.read_line(&mut auth_line).await {
                Ok(n) if n > 0 => {
                    let trimmed = auth_line.trim();
                    let token_matches = if trimmed.starts_with('{') {
                        // Attempt JSON parse with constant-time token comparison
                        serde_json::from_str::<serde_json::Value>(trimmed)
                            .ok()
                            .and_then(|v| v.get("token").and_then(|t| t.as_str()).map(|s| crate::pairing::constant_time_eq(s, &expected_token)))
                            .unwrap_or(false)
                    } else {
                        crate::pairing::constant_time_eq(trimmed, &expected_token)
                    };

                    if !token_matches {
                        warn!(peer = %peer_addr, "Camera stream authentication rejected (token mismatch)");
                        let _ = writer.write_all(b"ERROR: Invalid token\n").await;
                        return;
                    }

                    info!(peer = %peer_addr, "Camera stream authenticated! Streaming H.264 into FFmpeg V4L2 pipeline...");
                    let _ = writer.write_all(b"OK\n").await;

                    // Stream directly from TCP reader into FFmpeg stdin
                    let mut stream_reader = buf_reader.into_inner();
                    match tokio::io::copy(&mut stream_reader, &mut ffmpeg_stdin).await {
                        Ok(bytes_copied) => {
                            info!(bytes = bytes_copied, "Camera stream ended cleanly");
                        }
                        Err(e) => {
                            warn!(error = %e, "Camera stream socket interrupted");
                        }
                    }
                }
                _ => {
                    warn!(peer = %peer_addr, "Camera stream connection closed before auth token sent");
                }
            }
        }
        Err(e) => {
            error!(error = %e, "Camera stream listener accept failed");
        }
    }
}

/// Stops the camera ingestion pipeline and releases the V4L2 device.
pub async fn stop_camera() -> Result<String, String> {
    stop_camera_internal().await;
    broadcast_camera_state().await;
    Ok("Camera stream stopped".to_string())
}

async fn stop_camera_internal() {
    let mut worker_lock = ACTIVE_WORKER.lock().await;
    if let Some(mut worker) = worker_lock.take() {
        info!("Stopping FFmpeg camera ingestion worker and TCP listener");
        worker.listener_handle.abort();
        let _ = worker.child.kill().await;
    }

    let mut state_lock = CAMERA_STATE.lock().await;
    state_lock.is_active = false;
    state_lock.session_token = None;
    IS_CAMERA_ACTIVE.store(false, Ordering::SeqCst);
    crate::runtime_state::set_camera_active(false, String::new(), String::new(), 0);
}

/// Updates runtime camera controls (lens, torch, zoom ratio).
pub async fn set_camera_control(params: &serde_json::Value) -> Result<String, String> {
    let mut state_lock = CAMERA_STATE.lock().await;

    if let Some(lens) = params.get("lens").and_then(|v| v.as_str()) {
        state_lock.lens = lens.to_string();
    }
    if let Some(torch) = params.get("torch").and_then(|v| v.as_bool()) {
        state_lock.torch_on = torch;
    }
    if let Some(zoom) = params.get("zoom_ratio").and_then(|v| v.as_f64()) {
        state_lock.zoom_ratio = zoom as f32;
    }

    drop(state_lock);
    broadcast_camera_state().await;

    Ok("Camera controls updated".to_string())
}

/// Returns the current camera state as JSON.
pub async fn get_camera_state() -> Result<String, String> {
    let state_lock = CAMERA_STATE.lock().await;
    serde_json::to_string(&*state_lock).map_err(|e| format!("Serialization error: {}", e))
}

/// Reconciles state when a client disconnects from the WebSocket.
pub async fn reconcile_client_disconnect() {
    if IS_CAMERA_ACTIVE.load(Ordering::SeqCst) {
        info!("Client disconnected, cleaning up active camera stream");
        stop_camera_internal().await;
        broadcast_camera_state().await;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_detect_virtual_camera_device() {
        let (device, label) = detect_virtual_camera_device();
        assert!(!device.is_empty());
        assert!(!label.is_empty());
    }

    #[test]
    fn test_camera_state_default() {
        let state = CameraState::default();
        assert!(!state.is_active);
        assert_eq!(state.stream_port, DEFAULT_CAMERA_PORT);
        assert_eq!(state.fps, DEFAULT_FPS);
        assert_eq!(state.lens, "back");
    }

    #[test]
    fn test_generate_camera_session_token_is_secure() {
        let t1 = generate_camera_session_token();
        let t2 = generate_camera_session_token();
        assert_eq!(t1.len(), 32, "CSPRNG simple UUID hex token should be 32 characters");
        assert_ne!(t1, t2, "Successive CSPRNG tokens must be unique");
    }
}

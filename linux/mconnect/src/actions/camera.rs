use std::fs;
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Duration;
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWrite, AsyncWriteExt, BufReader};
use tokio::net::TcpListener;
use tokio::process::{Child, Command};
use tokio::sync::Mutex;
use tokio::task::JoinHandle;
use tracing::{error, info, warn};
use uuid::Uuid;


pub const DEFAULT_CAMERA_PORT: u16 = 8766;
pub const DEFAULT_CAMERA_DEVICE: &str = "/dev/video10";
pub const DEFAULT_RESOLUTION: &str = "1920x1080";
pub const DEFAULT_FPS: u32 = 30;

const MIN_CAMERA_FPS: u32 = 1;
const MAX_CAMERA_FPS: u32 = 60;
const MIN_CAMERA_PORT: u16 = 1024;
const MIN_CAMERA_WIDTH: u32 = 160;
const MAX_CAMERA_WIDTH: u32 = 3840;
const MIN_CAMERA_HEIGHT: u32 = 120;
const MAX_CAMERA_HEIGHT: u32 = 2160;

const CAMERA_ACCEPT_TIMEOUT: Duration = Duration::from_secs(30);
const CAMERA_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(5);
const CAMERA_AUTH_TIMEOUT: Duration = Duration::from_secs(5);
const MAX_AUTH_LINE_BYTES: usize = 1024;

#[derive(Debug, Clone)]
struct CameraServerConfig {
    bind_address: String,
    ws_port: u16,
    tls_enabled: bool,
}

impl Default for CameraServerConfig {
    fn default() -> Self {
        Self {
            bind_address: "0.0.0.0".to_string(),
            ws_port: 8765,
            tls_enabled: true,
        }
    }
}

/// Owns virtual camera server config, TLS acceptor, active worker, and state (no globals).
pub struct CameraService {
    server_config: std::sync::Mutex<CameraServerConfig>,
    tls_acceptor: std::sync::Mutex<Option<tokio_rustls::TlsAcceptor>>,
    state: Mutex<CameraState>,
    active_worker: Mutex<Option<CameraWorker>>,
    worker_id_counter: AtomicU64,
    state_watch: Mutex<Option<crate::channels::StateWatchers>>,
    is_active: AtomicBool,
}

impl Default for CameraService {
    fn default() -> Self {
        Self::new()
    }
}

impl CameraService {
    pub fn new() -> Self {
        Self {
            server_config: std::sync::Mutex::new(CameraServerConfig::default()),
            tls_acceptor: std::sync::Mutex::new(None),
            state: Mutex::new(CameraState::default()),
            active_worker: Mutex::new(None),
            worker_id_counter: AtomicU64::new(1),
            state_watch: Mutex::new(None),
            is_active: AtomicBool::new(false),
        }
    }

    pub fn set_tls_acceptor(&self, acceptor: Option<tokio_rustls::TlsAcceptor>) {
        *self.tls_acceptor.lock().unwrap() = acceptor;
    }

    pub fn set_server_config(&self, bind_address: String, ws_port: u16, tls_enabled: bool) {
        *self.server_config.lock().unwrap() = CameraServerConfig {
            bind_address,
            ws_port,
            tls_enabled,
        };
    }

    pub async fn set_state_watcher(&self, watch: crate::channels::StateWatchers) {
        *self.state_watch.lock().await = Some(watch);
    }

    pub async fn broadcast_state(&self) {
        let state = self.state.lock().await.clone();
        let maybe_watch = self.state_watch.lock().await.clone();
        if let Some(watch) = maybe_watch {
            watch.publish_camera(state);
        }
    }

    pub async fn start_camera(
        self: &Arc<Self>,
        params: &serde_json::Value,
        runtime: &crate::runtime_state::RuntimeState,
    ) -> Result<String, String> {
        let mut worker_lock = self.active_worker.lock().await;
        let mut state_lock = self.state.lock().await;

        if worker_lock.is_some() && state_lock.is_active {
            info!("Camera ingestion already running, returning active non-secret session info");
            return serde_json::to_string(&*state_lock)
                .map_err(|e| format!("Serialization error: {}", e));
        }

        let server_cfg = self.server_config.lock().unwrap().clone();
        let resolution = validate_resolution(params.get("resolution"))?;
        let fps = validate_fps(params.get("fps"))?;
        let port = validate_camera_port(params.get("port"), server_cfg.ws_port)?;

        let (v4l2_device, label) = if let Some(preferred_val) = params.get("preferred_device") {
            let preferred = preferred_val
                .as_str()
                .ok_or_else(|| "Invalid preferred_device: must be a string path".to_string())?;
            let name = is_verified_loopback_node(preferred)?;
            (preferred.to_string(), name)
        } else {
            let (dev, name) = detect_virtual_camera_device();
            let verified_name = is_verified_loopback_node(&dev)?;
            (dev, if name.is_empty() { verified_name } else { name })
        };

        let raw_acceptor = self.tls_acceptor.lock().unwrap().clone();
        let tls_acceptor = resolve_tls_mode(server_cfg.tls_enabled, raw_acceptor)?;

        let listener = TcpListener::bind((server_cfg.bind_address.as_str(), port))
            .await
            .map_err(|e| {
                format!(
                    "Failed to bind camera streaming socket {}:{}: {}",
                    server_cfg.bind_address, port, e
                )
            })?;

        let session_token = generate_camera_session_token();

        info!(
            device = %v4l2_device,
            resolution = %resolution,
            fps = fps,
            bind = %server_cfg.bind_address,
            port = port,
            tls = tls_acceptor.is_some(),
            "Spawning FFmpeg V4L2 ingestion pipeline"
        );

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

        let stdin = match child.stdin.take() {
            Some(s) => s,
            None => {
                let _ = child.kill().await;
                return Err("Failed to capture ffmpeg stdin".to_string());
            }
        };

        let worker_id = self.worker_id_counter.fetch_add(1, Ordering::SeqCst);
        let token_clone = session_token.clone();
        let svc = Arc::clone(self);
        let rt = runtime.clone();
        let listener_handle = tokio::spawn(async move {
            let _ = run_ingest_loop(
                listener,
                stdin,
                token_clone,
                tls_acceptor,
                CAMERA_ACCEPT_TIMEOUT,
                crate::server::is_trusted_peer_ip,
            )
            .await;
            svc.cleanup_worker_if_current(worker_id, &rt).await;
        });

        state_lock.is_active = true;
        state_lock.v4l2_device = v4l2_device.clone();
        state_lock.device_label = label;
        state_lock.resolution = resolution.clone();
        state_lock.fps = fps;
        state_lock.stream_port = port;
        self.is_active.store(true, Ordering::SeqCst);
        runtime.set_camera_active(true, v4l2_device.clone(), resolution, fps);

        *worker_lock = Some(CameraWorker {
            id: worker_id,
            child,
            listener_handle,
        });

        drop(state_lock);
        drop(worker_lock);

        self.broadcast_state().await;

        let reply = serde_json::json!({
            "status": "ready",
            "stream_port": port,
            "session_token": session_token,
            "v4l2_device": v4l2_device
        });

        Ok(reply.to_string())
    }

    async fn cleanup_worker_if_current(
        &self,
        worker_id: u64,
        runtime: &crate::runtime_state::RuntimeState,
    ) {
        let maybe_worker = {
            let mut worker_lock = self.active_worker.lock().await;
            if worker_lock.as_ref().map(|w| w.id) == Some(worker_id) {
                worker_lock.take()
            } else {
                None
            }
        };

        let Some(mut worker) = maybe_worker else {
            return;
        };

        info!(worker_id = worker_id, "Cleaning up exited camera ingestion worker");
        let _ = worker.child.kill().await;
        let _ = worker.child.wait().await;

        self.state.lock().await.is_active = false;
        self.is_active.store(false, Ordering::SeqCst);
        runtime.set_camera_active(false, String::new(), String::new(), 0);
        self.broadcast_state().await;
    }

    pub async fn stop_camera(
        &self,
        runtime: &crate::runtime_state::RuntimeState,
    ) -> Result<String, String> {
        self.stop_camera_internal(runtime).await;
        self.broadcast_state().await;
        Ok("Camera stream stopped".to_string())
    }

    async fn stop_camera_internal(&self, runtime: &crate::runtime_state::RuntimeState) {
        let mut worker_lock = self.active_worker.lock().await;
        if let Some(mut worker) = worker_lock.take() {
            info!("Stopping FFmpeg camera ingestion worker and TCP listener");
            worker.listener_handle.abort();
            let _ = worker.child.kill().await;
            let _ = worker.child.wait().await;
        }

        self.state.lock().await.is_active = false;
        self.is_active.store(false, Ordering::SeqCst);
        runtime.set_camera_active(false, String::new(), String::new(), 0);
    }

    pub async fn set_camera_control(&self, params: &serde_json::Value) -> Result<String, String> {
        let mut state_lock = self.state.lock().await;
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
        self.broadcast_state().await;
        Ok("Camera controls updated".to_string())
    }

    pub async fn get_camera_state(&self) -> Result<String, String> {
        let state_lock = self.state.lock().await;
        serde_json::to_string(&*state_lock).map_err(|e| format!("Serialization error: {}", e))
    }

    pub async fn reconcile_client_disconnect(&self, runtime: &crate::runtime_state::RuntimeState) {
        if self.is_active.load(Ordering::SeqCst) {
            info!("Client disconnected, cleaning up active camera stream");
            self.stop_camera_internal(runtime).await;
            self.broadcast_state().await;
        }
    }
}

/// Public camera state broadcast to connected clients.
///
/// `session_token` is intentionally excluded so it is never broadcast over
/// `camera_state` events or returned by `camera_get_state`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct CameraState {
    pub is_active: bool,
    pub v4l2_device: String,
    pub device_label: String,
    pub resolution: String,
    pub fps: u32,
    pub stream_port: u16,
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
            lens: "back".to_string(),
            torch_on: false,
            zoom_ratio: 1.0,
        }
    }
}

struct CameraWorker {
    id: u64,
    child: Child,
    listener_handle: JoinHandle<()>,
}


fn is_virtual_v4l2_sysfs_path(canonical_device_path: &Path) -> bool {
    canonical_device_path.starts_with("/sys/devices/virtual/video4linux")
}

fn is_loopback_device_name(name: &str) -> bool {
    let lower = name.trim().to_lowercase();
    lower.contains("virtual") || lower.contains("loopback") || lower.contains("dummy video")
}

fn validate_preferred_device_path(path: &str) -> Result<(), String> {
    let Some(suffix) = path.strip_prefix("/dev/video") else {
        return Err(format!(
            "Invalid preferred_device '{}': must match /dev/video<N>",
            path
        ));
    };
    if suffix.is_empty() || !suffix.bytes().all(|b| b.is_ascii_digit()) {
        return Err(format!(
            "Invalid preferred_device '{}': must match /dev/video<N>",
            path
        ));
    }
    Ok(())
}

fn validate_fps(raw: Option<&serde_json::Value>) -> Result<u32, String> {
    let Some(val) = raw else {
        return Ok(DEFAULT_FPS);
    };
    let parsed = val
        .as_u64()
        .ok_or_else(|| format!("Invalid fps '{}': must be an integer between {MIN_CAMERA_FPS} and {MAX_CAMERA_FPS}", val))?;
    if !(MIN_CAMERA_FPS as u64..=MAX_CAMERA_FPS as u64).contains(&parsed) {
        return Err(format!(
            "Invalid fps {parsed}: must be between {MIN_CAMERA_FPS} and {MAX_CAMERA_FPS}"
        ));
    }
    Ok(parsed as u32)
}

fn validate_camera_port(raw: Option<&serde_json::Value>, ws_port: u16) -> Result<u16, String> {
    let Some(val) = raw else {
        if DEFAULT_CAMERA_PORT == ws_port {
            return Err(format!(
                "Default camera port {} collides with WebSocket port {}",
                DEFAULT_CAMERA_PORT, ws_port
            ));
        }
        return Ok(DEFAULT_CAMERA_PORT);
    };
    let parsed = val
        .as_u64()
        .ok_or_else(|| format!("Invalid port '{}': must be an integer >= {MIN_CAMERA_PORT}", val))?;
    let port = u16::try_from(parsed)
        .map_err(|_| format!("Invalid port {parsed}: out of TCP port range"))?;
    if port < MIN_CAMERA_PORT {
        return Err(format!(
            "Invalid port {port}: must be >= {MIN_CAMERA_PORT}"
        ));
    }
    if port == ws_port {
        return Err(format!(
            "Invalid port {port}: collides with daemon WebSocket port {ws_port}"
        ));
    }
    Ok(port)
}

fn validate_resolution(raw: Option<&serde_json::Value>) -> Result<String, String> {
    let Some(val) = raw else {
        return Ok(DEFAULT_RESOLUTION.to_string());
    };
    let res = val
        .as_str()
        .ok_or_else(|| "Invalid resolution: must be a string formatted as WIDTHxHEIGHT".to_string())?;
    let Some((w_str, h_str)) = res.split_once('x') else {
        return Err(format!("Invalid resolution '{res}': expected WIDTHxHEIGHT"));
    };
    let w: u32 = w_str
        .parse()
        .map_err(|_| format!("Invalid resolution width in '{res}'"))?;
    let h: u32 = h_str
        .parse()
        .map_err(|_| format!("Invalid resolution height in '{res}'"))?;
    if !(MIN_CAMERA_WIDTH..=MAX_CAMERA_WIDTH).contains(&w)
        || !(MIN_CAMERA_HEIGHT..=MAX_CAMERA_HEIGHT).contains(&h)
    {
        return Err(format!(
            "Invalid resolution '{res}': dimensions must be within {MIN_CAMERA_WIDTH}x{MIN_CAMERA_HEIGHT}..{MAX_CAMERA_WIDTH}x{MAX_CAMERA_HEIGHT}"
        ));
    }
    Ok(format!("{w}x{h}"))
}

fn resolve_tls_mode(
    tls_enabled: bool,
    acceptor: Option<tokio_rustls::TlsAcceptor>,
) -> Result<Option<tokio_rustls::TlsAcceptor>, String> {
    if tls_enabled {
        match acceptor {
            Some(a) => Ok(Some(a)),
            None => Err(
                "Camera TLS acceptor unavailable; refusing plaintext video ingest".to_string(),
            ),
        }
    } else {
        Ok(None)
    }
}

fn is_verified_loopback_node(dev_path: &str) -> Result<String, String> {
    validate_preferred_device_path(dev_path)?;
    let path = Path::new(dev_path);
    let meta = fs::symlink_metadata(path).map_err(|_| {
        format!(
            "Device '{}' does not exist. Ensure v4l2loopback is loaded (modprobe v4l2loopback)",
            dev_path
        )
    })?;
    if meta.file_type().is_symlink() {
        return Err(format!(
            "Rejected preferred_device '{}': symlinks are not allowed",
            dev_path
        ));
    }
    let dev_name = path
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or_else(|| format!("Invalid preferred_device '{}'", dev_path))?;
    let sys_node_path = format!("/sys/class/video4linux/{dev_name}");
    let canonical_dev = fs::canonicalize(&sys_node_path).map_err(|_| {
        format!(
            "Device '{}' has no V4L2 sysfs entry; refusing non-loopback node",
            dev_path
        )
    })?;
    if !is_virtual_v4l2_sysfs_path(&canonical_dev) {
        return Err(format!(
            "Rejected preferred_device '{}': not a virtual v4l2loopback device",
            dev_path
        ));
    }
    let name = read_device_name(dev_path).unwrap_or_else(|| "Virtual Camera".to_string());
    Ok(name)
}

/// Detects an available V4L2 virtual camera / loopback device node.
pub fn detect_virtual_camera_device() -> (String, String) {
    // 1. Check default /dev/video10 only if it is a loopback node
    if let Ok(label) = is_verified_loopback_node(DEFAULT_CAMERA_DEVICE) {
        return (DEFAULT_CAMERA_DEVICE.to_string(), label);
    }

    // 2. Scan /sys/class/video4linux/
    if let Ok(entries) = fs::read_dir("/sys/class/video4linux") {
        for entry in entries.flatten() {
            let path = entry.path();
            let name_path = path.join("name");
            if let Ok(name) = fs::read_to_string(name_path) {
                let trimmed = name.trim();
                if is_loopback_device_name(trimmed) {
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

pub fn generate_camera_session_token() -> String {
    Uuid::new_v4().simple().to_string()
}

async fn read_bounded_line<R: AsyncBufReadExt + Unpin>(
    reader: &mut R,
    max_bytes: usize,
) -> std::io::Result<Option<String>> {
    let mut line = String::new();
    let mut limited = reader.take((max_bytes + 1) as u64);
    let n = limited.read_line(&mut line).await?;
    if n == 0 {
        return Ok(None);
    }
    if line.len() > max_bytes || (!line.ends_with('\n') && line.len() == max_bytes) {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidData,
            "Auth line exceeded maximum allowed length",
        ));
    }
    Ok(Some(line))
}

async fn run_ingest_loop<W, F>(
    listener: TcpListener,
    mut sink: W,
    expected_token: String,
    tls_acceptor: Option<tokio_rustls::TlsAcceptor>,
    accept_timeout: Duration,
    is_trusted_ip: F,
) -> Result<u64, String>
where
    W: AsyncWrite + Unpin,
    F: Fn(&IpAddr) -> bool,
{
    let deadline = tokio::time::Instant::now() + accept_timeout;
    info!(
        timeout_secs = accept_timeout.as_secs(),
        tls = tls_acceptor.is_some(),
        "Waiting for authenticated camera video stream connection..."
    );

    loop {
        let accepted = match tokio::time::timeout_at(deadline, listener.accept()).await {
            Ok(Ok(pair)) => pair,
            Ok(Err(e)) => {
                error!(error = %e, "Camera stream listener accept failed");
                return Err(format!("Accept failed: {e}"));
            }
            Err(_) => {
                warn!("Camera stream accept deadline expired before an authenticated client connected");
                return Err("Camera stream accept timed out".to_string());
            }
        };

        let (socket, peer_addr) = accepted;
        if !is_trusted_ip(&peer_addr.ip()) {
            warn!(peer = %peer_addr, "Camera stream connection rejected: untrusted peer IP");
            continue;
        }

        info!(peer = %peer_addr, "Camera stream connection received, negotiating stream...");

        let stream: crate::server::MaybeTlsStream = if let Some(ref acceptor) = tls_acceptor {
            match tokio::time::timeout(CAMERA_HANDSHAKE_TIMEOUT, acceptor.accept(socket)).await {
                Ok(Ok(tls_socket)) => crate::server::MaybeTlsStream::Tls(tls_socket),
                Ok(Err(e)) => {
                    warn!(peer = %peer_addr, error = %e, "TLS handshake failed on camera ingest socket; continuing to listen");
                    continue;
                }
                Err(_) => {
                    warn!(peer = %peer_addr, "TLS handshake timed out on camera ingest socket; continuing to listen");
                    continue;
                }
            }
        } else {
            crate::server::MaybeTlsStream::Plain(socket)
        };

        let (reader, mut writer) = tokio::io::split(stream);
        let mut buf_reader = BufReader::new(reader);

        let auth_result = tokio::time::timeout(
            CAMERA_AUTH_TIMEOUT,
            read_bounded_line(&mut buf_reader, MAX_AUTH_LINE_BYTES),
        )
        .await;

        let auth_line = match auth_result {
            Ok(Ok(Some(line))) => line,
            Ok(Ok(None)) => {
                warn!(peer = %peer_addr, "Camera stream closed before auth token sent; continuing to listen");
                continue;
            }
            Ok(Err(e)) => {
                warn!(peer = %peer_addr, error = %e, "Camera auth read rejected; continuing to listen");
                continue;
            }
            Err(_) => {
                warn!(peer = %peer_addr, "Camera auth read timed out; continuing to listen");
                continue;
            }
        };

        let trimmed = auth_line.trim();
        let token_matches = if trimmed.starts_with('{') {
            serde_json::from_str::<serde_json::Value>(trimmed)
                .ok()
                .and_then(|v| {
                    v.get("token")
                        .and_then(|t| t.as_str())
                        .map(|s| crate::pairing::constant_time_eq(s, &expected_token))
                })
                .unwrap_or(false)
        } else {
            crate::pairing::constant_time_eq(trimmed, &expected_token)
        };

        if !token_matches {
            warn!(peer = %peer_addr, "Camera stream auth rejected (token mismatch); continuing to listen");
            let _ = writer.write_all(b"ERROR: Invalid token\n").await;
            let _ = writer.flush().await;
            continue;
        }

        info!(peer = %peer_addr, "Camera stream authenticated! Streaming H.264 into FFmpeg V4L2 pipeline...");
        if let Err(e) = writer.write_all(b"OK\n").await {
            warn!(peer = %peer_addr, error = %e, "Failed writing OK response; continuing to listen");
            continue;
        }
        let _ = writer.flush().await;

        match tokio::io::copy(&mut buf_reader, &mut sink).await {
            Ok(bytes_copied) => {
                info!(bytes = bytes_copied, "Camera stream ended cleanly");
                return Ok(bytes_copied);
            }
            Err(e) => {
                warn!(error = %e, "Camera stream socket interrupted");
                return Err(format!("Stream interrupted: {e}"));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::net::TcpStream;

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
    fn test_camera_state_never_serializes_session_token() {
        let val = serde_json::to_value(CameraState::default()).unwrap();
        assert!(val.get("session_token").is_none());
    }

    #[test]
    fn test_generate_camera_session_token_is_secure() {
        let t1 = generate_camera_session_token();
        let t2 = generate_camera_session_token();
        assert_eq!(t1.len(), 32, "CSPRNG simple UUID hex token should be 32 characters");
        assert_ne!(t1, t2, "Successive CSPRNG tokens must be unique");
    }

    #[test]
    fn test_validate_preferred_device_path() {
        assert!(validate_preferred_device_path("/dev/video0").is_ok());
        assert!(validate_preferred_device_path("/dev/video10").is_ok());
        assert!(validate_preferred_device_path("/etc/passwd").is_err());
        assert!(validate_preferred_device_path("/dev/video10/../null").is_err());
        assert!(validate_preferred_device_path("/dev/video").is_err());
        assert!(validate_preferred_device_path("video10").is_err());
        assert!(validate_preferred_device_path("/dev/video10a").is_err());
        assert!(validate_preferred_device_path("/dev/sda").is_err());
    }

    #[test]
    fn test_is_virtual_v4l2_sysfs_path() {
        assert!(is_virtual_v4l2_sysfs_path(Path::new(
            "/sys/devices/virtual/video4linux/video10"
        )));
        assert!(!is_virtual_v4l2_sysfs_path(Path::new(
            "/sys/devices/pci0000:00/0000:00:14.0/usb1/1-6/1-6:1.0/video4linux/video4"
        )));
    }

    #[test]
    fn test_is_loopback_device_name() {
        assert!(is_loopback_device_name("MConnect Virtual Camera"));
        assert!(is_loopback_device_name("v4l2loopback"));
        assert!(is_loopback_device_name("Dummy video device (0x0000)"));
        assert!(!is_loopback_device_name("Integrated_Webcam_HD"));
    }

    #[test]
    fn test_validate_fps() {
        assert_eq!(validate_fps(None).unwrap(), DEFAULT_FPS);
        assert_eq!(validate_fps(Some(&serde_json::json!(1))).unwrap(), 1);
        assert_eq!(validate_fps(Some(&serde_json::json!(60))).unwrap(), 60);
        assert!(validate_fps(Some(&serde_json::json!(0))).is_err());
        assert!(validate_fps(Some(&serde_json::json!(61))).is_err());
        assert!(validate_fps(Some(&serde_json::json!(-5))).is_err());
        assert!(validate_fps(Some(&serde_json::json!("30"))).is_err());
    }

    #[test]
    fn test_validate_camera_port() {
        assert_eq!(validate_camera_port(None, 8765).unwrap(), DEFAULT_CAMERA_PORT);
        assert!(validate_camera_port(None, 8766).is_err());
        assert_eq!(validate_camera_port(Some(&serde_json::json!(9000)), 8765).unwrap(), 9000);
        assert!(validate_camera_port(Some(&serde_json::json!(80)), 8765).is_err());
        assert!(validate_camera_port(Some(&serde_json::json!(1023)), 8765).is_err());
        assert!(validate_camera_port(Some(&serde_json::json!(8765)), 8765).is_err());
        assert!(validate_camera_port(Some(&serde_json::json!(70000)), 8765).is_err());
    }

    #[test]
    fn test_validate_resolution() {
        assert_eq!(validate_resolution(None).unwrap(), DEFAULT_RESOLUTION);
        assert_eq!(validate_resolution(Some(&serde_json::json!("1280x720"))).unwrap(), "1280x720");
        assert!(validate_resolution(Some(&serde_json::json!("0x0"))).is_err());
        assert!(validate_resolution(Some(&serde_json::json!("99999x1080"))).is_err());
        assert!(validate_resolution(Some(&serde_json::json!("1920*1080"))).is_err());
    }

    #[test]
    fn test_resolve_tls_mode_fails_closed() {
        assert!(resolve_tls_mode(true, None).is_err());
        assert!(resolve_tls_mode(false, None).unwrap().is_none());
    }

    #[tokio::test]
    async fn test_ingest_loop_survives_bad_connection_then_accepts_valid() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let token = generate_camera_session_token();
        let expected = token.clone();

        let (sink_tx, mut sink_rx) = tokio::io::duplex(1024);
        let server_task = tokio::spawn(async move {
            run_ingest_loop(
                listener,
                sink_tx,
                expected,
                None,
                Duration::from_secs(5),
                |ip| ip.is_loopback(),
            )
            .await
        });

        // 1. Bad token connection must be rejected without stopping the listener.
        let mut bad_client = TcpStream::connect(addr).await.unwrap();
        bad_client.write_all(b"{\"token\":\"wrong\"}\n").await.unwrap();
        let mut bad_resp = String::new();
        let mut bad_reader = BufReader::new(bad_client);
        bad_reader.read_line(&mut bad_resp).await.unwrap();
        assert!(bad_resp.starts_with("ERROR:"));

        // 2. Oversized auth line must also be rejected cleanly.
        let mut big_client = TcpStream::connect(addr).await.unwrap();
        let big = vec![b'A'; MAX_AUTH_LINE_BYTES + 16];
        big_client.write_all(&big).await.unwrap();
        drop(big_client);

        // 3. Valid client must still connect, authenticate, and stream H.264 payload.
        let mut good_client = TcpStream::connect(addr).await.unwrap();
        let auth = format!("{{\"token\":\"{token}\"}}\n");
        good_client.write_all(auth.as_bytes()).await.unwrap();
        let (r, mut w) = good_client.into_split();
        let mut resp = String::new();
        BufReader::new(r).read_line(&mut resp).await.unwrap();
        assert_eq!(resp, "OK\n");

        w.write_all(b"\x00\x00\x00\x01H264").await.unwrap();
        w.shutdown().await.unwrap();

        let copied = server_task.await.unwrap().unwrap();
        assert_eq!(copied, 8);

        let mut received = vec![0u8; 8];
        sink_rx.read_exact(&mut received).await.unwrap();
        assert_eq!(&received, b"\x00\x00\x00\x01H264");
    }

    #[tokio::test]
    async fn test_ingest_loop_accept_timeout() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let (sink_tx, _sink_rx) = tokio::io::duplex(64);
        let res = run_ingest_loop(
            listener,
            sink_tx,
            generate_camera_session_token(),
            None,
            Duration::from_millis(80),
            |ip| ip.is_loopback(),
        )
        .await;
        assert!(res.is_err());
    }
}

use serde::{Deserialize, Serialize};
use std::fs;
use std::path::PathBuf;
use std::sync::{Arc, LazyLock, Mutex};
use std::time::{SystemTime, UNIX_EPOCH};
use tracing::{debug, info};

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct ConnectedClientInfo {
    pub device_id: String,
    pub device_name: String,
    pub ip: String,
    pub connected_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CameraRuntimeInfo {
    pub active: bool,
    pub device: String,
    pub resolution: String,
    pub fps: u32,
}

impl Default for CameraRuntimeInfo {
    fn default() -> Self {
        Self {
            active: false,
            device: "/dev/video10".to_string(),
            resolution: "1920x1080".to_string(),
            fps: 30,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct AudioRuntimeInfo {
    pub mic_active: bool,
    pub headphone_active: bool,
    #[serde(default)]
    pub recording_active: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WirelessAdbRuntimeInfo {
    pub enabled: bool,
    pub connected: bool,
    pub endpoint: Option<String>,
    pub state: String,
    pub message: Option<String>,
}

impl Default for WirelessAdbRuntimeInfo {
    fn default() -> Self {
        Self {
            enabled: false,
            connected: false,
            endpoint: None,
            state: "disconnected".to_string(),
            message: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ScreenShareRuntimeInfo {
    pub active: bool,
    pub serial: Option<String>,
    pub endpoint: Option<String>,
    pub pid: Option<u32>,
    pub state: String,
    pub message: Option<String>,
}

impl Default for ScreenShareRuntimeInfo {
    fn default() -> Self {
        Self {
            active: false,
            serial: None,
            endpoint: None,
            pid: None,
            state: "idle".to_string(),
            message: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct PendingPairingInfo {
    pub request_id: String,
    pub device_id: String,
    pub device_name: String,
    pub ip: String,
    pub expires_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DaemonRuntimeState {
    pub running: bool,
    pub daemon_id: String,
    pub friendly_name: String,
    pub hostname: String,
    pub port: u16,
    pub video_port: u16,
    pub connected: bool,
    pub connected_count: usize,
    pub client: Option<ConnectedClientInfo>,
    pub camera: CameraRuntimeInfo,
    pub audio: AudioRuntimeInfo,
    pub last_clipboard_snippet: Option<String>,
    pub paired_devices_count: usize,
    #[serde(default)]
    pub pending_pairing: Option<PendingPairingInfo>,
    #[serde(default)]
    pub wireless_adb: WirelessAdbRuntimeInfo,
    #[serde(default)]
    pub screen_share: ScreenShareRuntimeInfo,
    pub last_updated: u64,
}

impl Default for DaemonRuntimeState {
    fn default() -> Self {
        Self {
            running: false,
            daemon_id: String::new(),
            friendly_name: String::new(),
            hostname: String::new(),
            port: 8765,
            video_port: 8766,
            connected: false,
            connected_count: 0,
            client: None,
            camera: CameraRuntimeInfo::default(),
            audio: AudioRuntimeInfo::default(),
            last_clipboard_snippet: None,
            paired_devices_count: 0,
            pending_pairing: None,
            wireless_adb: WirelessAdbRuntimeInfo::default(),
            screen_share: ScreenShareRuntimeInfo::default(),
            last_updated: now_secs(),
        }
    }
}

static RUNTIME_STATE: LazyLock<Arc<Mutex<DaemonRuntimeState>>> =
    LazyLock::new(|| Arc::new(Mutex::new(DaemonRuntimeState::default())));

fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

#[cfg(unix)]
fn get_current_uid() -> u32 {
    unsafe extern "C" {
        fn getuid() -> u32;
    }
    unsafe { getuid() }
}

/// Resolves a secure, user-private runtime directory.
/// Prefers `dirs::runtime_dir()` or `$XDG_RUNTIME_DIR`.
/// If neither is set, safely isolates into a private `/tmp/mconnect-user-<uid>/` with 0700 permissions.
pub fn resolve_secure_runtime_dir() -> PathBuf {
    if let Some(runtime_dir) = dirs::runtime_dir() {
        return runtime_dir;
    }
    if let Ok(runtime_dir) = std::env::var("XDG_RUNTIME_DIR") {
        if !runtime_dir.is_empty() {
            return PathBuf::from(runtime_dir);
        }
    }

    #[cfg(unix)]
    {
        use std::os::unix::fs::{DirBuilderExt, PermissionsExt};
        let uid = get_current_uid();
        let fallback_dir = std::env::temp_dir().join(format!("mconnect-user-{}", uid));
        let mut builder = std::fs::DirBuilder::new();
        builder.recursive(true);
        builder.mode(0o700);
        let _ = builder.create(&fallback_dir);
        let _ = std::fs::set_permissions(&fallback_dir, std::fs::Permissions::from_mode(0o700));
        fallback_dir
    }

    #[cfg(not(unix))]
    {
        let fallback_dir = std::env::temp_dir().join("mconnect-runtime");
        let _ = std::fs::create_dir_all(&fallback_dir);
        fallback_dir
    }
}

pub fn get_state_file_path() -> PathBuf {
    resolve_secure_runtime_dir().join("mconnect-state.json")
}

fn write_state_file_atomic(state: &DaemonRuntimeState) {
    let target_path = get_state_file_path();
    let temp_path = target_path.with_extension("json.tmp");

    if let Ok(json_str) = serde_json::to_string_pretty(state) {
        let mut options = std::fs::OpenOptions::new();
        options.write(true).create(true).truncate(true);

        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }

        let write_res = options.open(&temp_path).and_then(|mut f| {
            use std::io::Write;
            f.write_all(json_str.as_bytes())?;
            f.flush()
        });

        if let Err(e) = write_res {
            debug!("Failed to write temporary state file {}: {e}", temp_path.display());
            return;
        }

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&temp_path, fs::Permissions::from_mode(0o600));
        }

        if let Err(e) = fs::rename(&temp_path, &target_path) {
            debug!("Failed to rename state file to {}: {e}", target_path.display());
        } else {
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = fs::set_permissions(&target_path, fs::Permissions::from_mode(0o600));
            }
        }
    }
}

pub fn init_runtime_state(
    daemon_id: String,
    friendly_name: String,
    hostname: String,
    port: u16,
    video_port: u16,
    paired_count: usize,
) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.running = true;
    lock.daemon_id = daemon_id;
    lock.friendly_name = friendly_name;
    lock.hostname = hostname;
    lock.port = port;
    lock.video_port = video_port;
    lock.paired_devices_count = paired_count;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
    info!(path = %get_state_file_path().display(), "Initialized daemon runtime state file");
}

pub fn set_client_connected(device_id: String, device_name: String, ip: String) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.connected = true;
    lock.connected_count += 1;
    lock.client = Some(ConnectedClientInfo {
        device_id,
        device_name,
        ip,
        connected_at: now_secs(),
    });
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn set_client_disconnected() {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.connected_count = lock.connected_count.saturating_sub(1);
    if lock.connected_count == 0 {
        lock.connected = false;
        lock.client = None;
        lock.camera.active = false;
        lock.audio.mic_active = false;
        lock.audio.recording_active = false;
    }
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn set_camera_active(active: bool, device: String, resolution: String, fps: u32) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.camera.active = active;
    lock.camera.device = device;
    lock.camera.resolution = resolution;
    lock.camera.fps = fps;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn set_mic_active(active: bool) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.audio.mic_active = active;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn set_headphone_active(active: bool) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    if lock.audio.headphone_active == active {
        return;
    }
    lock.audio.headphone_active = active;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn set_recording_active(active: bool) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    if lock.audio.recording_active == active {
        return;
    }
    lock.audio.recording_active = active;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn is_mic_active() -> bool {
    let lock = RUNTIME_STATE.lock().unwrap();
    lock.audio.mic_active
}

pub fn is_camera_active() -> bool {
    let lock = RUNTIME_STATE.lock().unwrap();
    lock.camera.active
}

pub fn set_pending_pairing(pending: Option<PendingPairingInfo>) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.pending_pairing = pending;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn get_pending_pairing() -> Option<PendingPairingInfo> {
    let lock = RUNTIME_STATE.lock().unwrap();
    lock.pending_pairing.clone()
}

pub fn set_wireless_adb_state(info: WirelessAdbRuntimeInfo) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.wireless_adb = info;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn get_connected_client_ip() -> Option<std::net::IpAddr> {
    let lock = RUNTIME_STATE.lock().unwrap();
    let client = lock.client.as_ref()?;
    client.ip.parse().ok()
}

pub fn get_connected_client_name() -> Option<String> {
    let lock = RUNTIME_STATE.lock().unwrap();
    lock.client.as_ref().map(|c| c.device_name.clone())
}

pub fn set_screen_share_state(info: ScreenShareRuntimeInfo) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.screen_share = info;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn set_clipboard_snippet(snippet: String) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    let truncated = if snippet.chars().count() > 80 {
        let mut s: String = snippet.chars().take(77).collect();
        s.push_str("...");
        s
    } else {
        snippet
    };
    lock.last_clipboard_snippet = Some(truncated);
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn update_paired_count(count: usize) {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.paired_devices_count = count;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

pub fn cleanup_runtime_state() {
    let mut lock = RUNTIME_STATE.lock().unwrap();
    lock.running = false;
    lock.connected = false;
    lock.connected_count = 0;
    lock.client = None;
    lock.last_updated = now_secs();
    write_state_file_atomic(&lock);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_runtime_state_transitions() {
        init_runtime_state(
            "test-daemon-uuid".to_string(),
            "test-host".to_string(),
            "archlinux".to_string(),
            8765,
            8766,
            2,
        );

        set_client_connected("dev-123".to_string(), "Pixel 8".to_string(), "192.168.1.50".to_string());
        {
            let lock = RUNTIME_STATE.lock().unwrap();
            assert!(lock.connected);
            assert_eq!(lock.connected_count, 1);
            let client = lock.client.as_ref().unwrap();
            assert_eq!(client.device_id, "dev-123");
            assert_eq!(client.device_name, "Pixel 8");
        }

        set_camera_active(true, "/dev/video10".to_string(), "1920x1080".to_string(), 30);
        {
            let lock = RUNTIME_STATE.lock().unwrap();
            assert!(lock.camera.active);
            assert_eq!(lock.camera.fps, 30);
        }

        set_clipboard_snippet("Short snippet".to_string());
        {
            let lock = RUNTIME_STATE.lock().unwrap();
            assert_eq!(lock.last_clipboard_snippet.as_deref(), Some("Short snippet"));
        }

        set_recording_active(true);
        set_headphone_active(true);
        {
            let lock = RUNTIME_STATE.lock().unwrap();
            assert!(lock.audio.recording_active);
            assert!(lock.audio.headphone_active);
        }

        set_client_disconnected();
        {
            let lock = RUNTIME_STATE.lock().unwrap();
            assert!(!lock.connected);
            assert_eq!(lock.connected_count, 0);
            assert!(lock.client.is_none());
            assert!(!lock.camera.active);
            assert!(!lock.audio.recording_active);
        }
    }

    #[test]
    #[cfg(unix)]
    fn test_runtime_state_file_permissions_0600() {
        use std::os::unix::fs::PermissionsExt;

        let state = DaemonRuntimeState::default();
        write_state_file_atomic(&state);

        let path = get_state_file_path();
        assert!(path.exists(), "State file must exist after writing");
        let meta = fs::metadata(&path).expect("failed to read metadata");
        let mode = meta.permissions().mode() & 0o777;
        assert_eq!(mode, 0o600, "mconnect-state.json must have 0600 permissions");
    }
}

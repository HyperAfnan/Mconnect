use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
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

struct RuntimeStateStore {
    snapshot: DaemonRuntimeState,
    clients: HashMap<String, ConnectedClientInfo>,
    client_order: Vec<String>,
}

impl Default for RuntimeStateStore {
    fn default() -> Self {
        Self {
            snapshot: DaemonRuntimeState::default(),
            clients: HashMap::new(),
            client_order: Vec::new(),
        }
    }
}

impl RuntimeStateStore {
    fn sync_client_summary(&mut self) {
        self.snapshot.connected_count = self.clients.len();
        self.snapshot.connected = !self.clients.is_empty();
        self.snapshot.client = self
            .client_order
            .iter()
            .find_map(|id| self.clients.get(id))
            .cloned();
    }
}

/// Cloneable handle to the daemon's runtime state snapshot and connected client map.
/// Owned explicitly by `AppState` (no global mutable singleton).
#[derive(Clone, Default)]
pub struct RuntimeState {
    inner: Arc<Mutex<RuntimeStateStore>>,
}

impl RuntimeState {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn init(
        &self,
        daemon_id: String,
        friendly_name: String,
        hostname: String,
        port: u16,
        video_port: u16,
        paired_count: usize,
    ) {
        let mut store = self.inner.lock().unwrap();
        store.snapshot.running = true;
        store.snapshot.daemon_id = daemon_id;
        store.snapshot.friendly_name = friendly_name;
        store.snapshot.hostname = hostname;
        store.snapshot.port = port;
        store.snapshot.video_port = video_port;
        store.snapshot.paired_devices_count = paired_count;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
        info!(path = %get_state_file_path().display(), "Initialized daemon runtime state file");
    }

    pub fn set_client_connected(
        &self,
        session_id: String,
        device_id: String,
        device_name: String,
        ip: String,
    ) {
        let mut store = self.inner.lock().unwrap();
        let info = ConnectedClientInfo {
            device_id,
            device_name,
            ip,
            connected_at: now_secs(),
        };
        if !store.clients.contains_key(&session_id) {
            store.client_order.push(session_id.clone());
        }
        store.clients.insert(session_id, info);
        store.sync_client_summary();
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    /// Removes `session_id` from active connected clients.
    /// Returns `true` if this was the last connected session.
    pub fn set_client_disconnected(&self, session_id: &str) -> bool {
        let mut store = self.inner.lock().unwrap();
        store.clients.remove(session_id);
        store.client_order.retain(|id| id != session_id);
        store.sync_client_summary();

        let is_last = store.clients.is_empty();
        if is_last {
            store.snapshot.camera.active = false;
            store.snapshot.audio.mic_active = false;
            store.snapshot.audio.recording_active = false;
            store.snapshot.last_clipboard_snippet = None;
        }
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
        is_last
    }

    pub fn set_camera_active(&self, active: bool, device: String, resolution: String, fps: u32) {
        let mut store = self.inner.lock().unwrap();
        store.snapshot.camera.active = active;
        store.snapshot.camera.device = device;
        store.snapshot.camera.resolution = resolution;
        store.snapshot.camera.fps = fps;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    pub fn set_mic_active(&self, active: bool) {
        let mut store = self.inner.lock().unwrap();
        store.snapshot.audio.mic_active = active;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    pub fn set_headphone_active(&self, active: bool) {
        let mut store = self.inner.lock().unwrap();
        if store.snapshot.audio.headphone_active == active {
            return;
        }
        store.snapshot.audio.headphone_active = active;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    pub fn set_recording_active(&self, active: bool) {
        let mut store = self.inner.lock().unwrap();
        if store.snapshot.audio.recording_active == active {
            return;
        }
        store.snapshot.audio.recording_active = active;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    pub fn is_mic_active(&self) -> bool {
        self.inner.lock().unwrap().snapshot.audio.mic_active
    }

    pub fn is_camera_active(&self) -> bool {
        self.inner.lock().unwrap().snapshot.camera.active
    }

    pub fn set_pending_pairing(&self, pending: Option<PendingPairingInfo>) {
        let mut store = self.inner.lock().unwrap();
        store.snapshot.pending_pairing = pending;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    #[allow(dead_code)]
    pub fn get_pending_pairing(&self) -> Option<PendingPairingInfo> {
        self.inner.lock().unwrap().snapshot.pending_pairing.clone()
    }

    pub fn set_wireless_adb_state(&self, info: WirelessAdbRuntimeInfo) {
        let mut store = self.inner.lock().unwrap();
        store.snapshot.wireless_adb = info;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    pub fn get_connected_client_ip(&self) -> Option<std::net::IpAddr> {
        let store = self.inner.lock().unwrap();
        let client = store.snapshot.client.as_ref()?;
        client.ip.parse().ok()
    }

    pub fn get_connected_client_name(&self) -> Option<String> {
        self.inner.lock().unwrap().snapshot.client.as_ref().map(|c| c.device_name.clone())
    }

    pub fn set_screen_share_state(&self, info: ScreenShareRuntimeInfo) {
        let mut store = self.inner.lock().unwrap();
        store.snapshot.screen_share = info;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    pub fn set_clipboard_snippet(&self, snippet: String) {
        let mut store = self.inner.lock().unwrap();
        if !store.snapshot.connected {
            return;
        }
        let truncated = if snippet.chars().count() > 80 {
            let mut s: String = snippet.chars().take(77).collect();
            s.push_str("...");
            s
        } else {
            snippet
        };
        store.snapshot.last_clipboard_snippet = Some(truncated);
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    pub fn update_paired_count(&self, count: usize) {
        let mut store = self.inner.lock().unwrap();
        store.snapshot.paired_devices_count = count;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }

    pub fn snapshot(&self) -> DaemonRuntimeState {
        self.inner.lock().unwrap().snapshot.clone()
    }

    pub fn cleanup(&self) {
        let mut store = self.inner.lock().unwrap();
        store.clients.clear();
        store.client_order.clear();
        store.snapshot.running = false;
        store.snapshot.connected = false;
        store.snapshot.connected_count = 0;
        store.snapshot.client = None;
        store.snapshot.last_clipboard_snippet = None;
        store.snapshot.last_updated = now_secs();
        write_state_file_atomic(&store.snapshot);
    }
}

// Temporary process-wide bridge during action-module migration. Action modules
// receive their `RuntimeState` from `AppState` at init time; `AppState` itself
// never touches this slot.
static PROCESS_RUNTIME: std::sync::OnceLock<RuntimeState> = std::sync::OnceLock::new();

pub fn bind_process_runtime(runtime: RuntimeState) {
    let _ = PROCESS_RUNTIME.set(runtime);
}

fn current_runtime() -> RuntimeState {
    PROCESS_RUNTIME.get_or_init(RuntimeState::new).clone()
}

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
    current_runtime().init(daemon_id, friendly_name, hostname, port, video_port, paired_count);
}

pub fn set_client_connected(
    session_id: String,
    device_id: String,
    device_name: String,
    ip: String,
) {
    current_runtime().set_client_connected(session_id, device_id, device_name, ip);
}

/// Removes `session_id` from active connected clients.
/// Returns `true` if this was the last connected session (callers should tear down shared subsystems).
pub fn set_client_disconnected(session_id: &str) -> bool {
    current_runtime().set_client_disconnected(session_id)
}

pub fn set_camera_active(active: bool, device: String, resolution: String, fps: u32) {
    current_runtime().set_camera_active(active, device, resolution, fps);
}

pub fn set_mic_active(active: bool) {
    current_runtime().set_mic_active(active);
}

pub fn set_headphone_active(active: bool) {
    current_runtime().set_headphone_active(active);
}

pub fn set_recording_active(active: bool) {
    current_runtime().set_recording_active(active);
}

pub fn is_mic_active() -> bool {
    current_runtime().is_mic_active()
}

pub fn is_camera_active() -> bool {
    current_runtime().is_camera_active()
}

pub fn set_pending_pairing(pending: Option<PendingPairingInfo>) {
    current_runtime().set_pending_pairing(pending);
}

pub fn get_pending_pairing() -> Option<PendingPairingInfo> {
    current_runtime().get_pending_pairing()
}

pub fn set_wireless_adb_state(info: WirelessAdbRuntimeInfo) {
    current_runtime().set_wireless_adb_state(info);
}

pub fn get_connected_client_ip() -> Option<std::net::IpAddr> {
    current_runtime().get_connected_client_ip()
}

pub fn get_connected_client_name() -> Option<String> {
    current_runtime().get_connected_client_name()
}

pub fn set_screen_share_state(info: ScreenShareRuntimeInfo) {
    current_runtime().set_screen_share_state(info);
}

pub fn set_clipboard_snippet(snippet: String) {
    current_runtime().set_clipboard_snippet(snippet);
}

pub fn update_paired_count(count: usize) {
    current_runtime().update_paired_count(count);
}

pub fn get_runtime_state_snapshot() -> DaemonRuntimeState {
    current_runtime().snapshot()
}

pub fn cleanup_runtime_state() {
    current_runtime().cleanup();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_runtime_state_transitions() {
        let rt = RuntimeState::new();
        rt.init(
            "test-daemon-uuid".to_string(),
            "test-host".to_string(),
            "archlinux".to_string(),
            8765,
            8766,
            2,
        );

        rt.set_client_connected(
            "sess-1".to_string(),
            "dev-123".to_string(),
            "Pixel 8".to_string(),
            "192.168.1.50".to_string(),
        );
        {
            let snap = rt.snapshot();
            assert!(snap.connected);
            assert_eq!(snap.connected_count, 1);
            let client = snap.client.as_ref().unwrap();
            assert_eq!(client.device_id, "dev-123");
            assert_eq!(client.device_name, "Pixel 8");
        }

        // Second client connects without overwriting the primary client metadata
        rt.set_client_connected(
            "sess-2".to_string(),
            "dev-456".to_string(),
            "Pixel 9".to_string(),
            "192.168.1.51".to_string(),
        );
        {
            let snap = rt.snapshot();
            assert_eq!(snap.connected_count, 2);
            assert_eq!(snap.client.as_ref().unwrap().device_id, "dev-123");
        }

        rt.set_camera_active(true, "/dev/video10".to_string(), "1920x1080".to_string(), 30);
        {
            let snap = rt.snapshot();
            assert!(snap.camera.active);
            assert_eq!(snap.camera.fps, 30);
        }

        rt.set_clipboard_snippet("Short snippet".to_string());
        {
            let snap = rt.snapshot();
            assert_eq!(snap.last_clipboard_snippet.as_deref(), Some("Short snippet"));
        }

        rt.set_recording_active(true);
        rt.set_headphone_active(true);
        {
            let snap = rt.snapshot();
            assert!(snap.audio.recording_active);
            assert!(snap.audio.headphone_active);
        }

        // Disconnecting first client promotes second client and preserves active subsystems + snippet
        assert!(!rt.set_client_disconnected("sess-1"));
        {
            let snap = rt.snapshot();
            assert!(snap.connected);
            assert_eq!(snap.connected_count, 1);
            assert_eq!(snap.client.as_ref().unwrap().device_id, "dev-456");
            assert!(snap.camera.active);
            assert!(snap.audio.recording_active);
            assert_eq!(snap.last_clipboard_snippet.as_deref(), Some("Short snippet"));
        }

        // Disconnecting final client clears client, subsystems, and clipboard snippet
        assert!(rt.set_client_disconnected("sess-2"));
        {
            let snap = rt.snapshot();
            assert!(!snap.connected);
            assert_eq!(snap.connected_count, 0);
            assert!(snap.client.is_none());
            assert!(!snap.camera.active);
            assert!(!snap.audio.recording_active);
            assert!(snap.last_clipboard_snippet.is_none());
        }

        // Setting clipboard snippet while disconnected must not persist anything
        rt.set_clipboard_snippet("Secret while offline".to_string());
        assert!(rt.snapshot().last_clipboard_snippet.is_none());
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

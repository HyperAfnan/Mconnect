use serde::{Deserialize, Serialize};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, LazyLock};
use tokio::process::Command;
use tokio::sync::Mutex;
use tracing::{info, warn};


/// Default background verification interval for auto audio routing (in seconds).
/// Tuned to 5 seconds per user instruction for near-instant reactive routing.
pub const DEFAULT_ROUTING_CHECK_INTERVAL_SECS: u64 = 5;

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum AudioDeviceType {
    Bluetooth,
    Wired,
    Usb,
    None,
}

impl AudioDeviceType {
    pub fn as_str(&self) -> &'static str {
        match self {
            AudioDeviceType::Bluetooth => "bluetooth",
            AudioDeviceType::Wired => "wired",
            AudioDeviceType::Usb => "usb",
            AudioDeviceType::None => "none",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct BluetoothAudioSink {
    pub name: String,
    pub description: String,
    pub mac_address: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DetectedTargetDevice {
    pub name: String,
    pub description: String,
    pub device_type: AudioDeviceType,
    pub port: Option<String>,
    pub is_active: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct AudioRoutingStatus {
    pub enabled: bool,
    pub is_connected: bool,
    pub device_name: Option<String>,
    pub sink_name: Option<String>,
    #[serde(default)]
    pub device_type: Option<String>,
    pub is_active_output: bool,
    pub check_interval_secs: u64,
}

pub struct AudioRouterState {
    pub enabled: AtomicBool,
    pub check_interval_secs: AtomicU64,
    pub stored_sink: Mutex<Option<String>>,
    pub stored_device: Mutex<Option<String>>,
    pub stored_device_type: Mutex<Option<String>>,
    pub last_status: Mutex<Option<AudioRoutingStatus>>,
}

impl AudioRouterState {
    pub fn new(interval_secs: u64) -> Self {
        Self {
            enabled: AtomicBool::new(true),
            check_interval_secs: AtomicU64::new(interval_secs),
            stored_sink: Mutex::new(None),
            stored_device: Mutex::new(None),
            stored_device_type: Mutex::new(None),
            last_status: Mutex::new(None),
        }
    }

    pub fn is_enabled(&self) -> bool {
        self.enabled.load(Ordering::SeqCst)
    }

    pub fn set_enabled(&self, val: bool) {
        self.enabled.store(val, Ordering::SeqCst);
    }

    pub fn toggle_enabled(&self) -> bool {
        let prev = self.enabled.fetch_xor(true, Ordering::SeqCst);
        !prev
    }

    pub fn get_check_interval_secs(&self) -> u64 {
        self.check_interval_secs.load(Ordering::SeqCst)
    }

    pub fn set_check_interval_secs(&self, secs: u64) {
        self.check_interval_secs.store(secs, Ordering::SeqCst);
    }
}

static ROUTER_STATE: LazyLock<Arc<AudioRouterState>> = LazyLock::new(|| {
    Arc::new(AudioRouterState::new(DEFAULT_ROUTING_CHECK_INTERVAL_SECS))
});

static PW_MONITOR: LazyLock<Arc<Mutex<Option<Arc<super::pipewire_monitor::PipeWireMonitor>>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

pub async fn set_pipewire_monitor(monitor: Arc<super::pipewire_monitor::PipeWireMonitor>) {
    let mut lock = PW_MONITOR.lock().await;
    *lock = Some(monitor);
}

static STATE_WATCH: LazyLock<Arc<Mutex<Option<crate::channels::StateWatchers>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

static CONFIG_PATH: LazyLock<Arc<Mutex<Option<std::path::PathBuf>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

pub async fn set_state_watcher(watch: crate::channels::StateWatchers) {
    let mut lock = STATE_WATCH.lock().await;
    *lock = Some(watch);
}

pub async fn set_config_persistence(path: std::path::PathBuf, initial_enabled: bool) {
    ROUTER_STATE.set_enabled(initial_enabled);
    let mut lock = CONFIG_PATH.lock().await;
    *lock = Some(path);
}

async fn persist_enabled_state(enabled: bool) {
    let Some(path) = CONFIG_PATH.lock().await.clone() else {
        return;
    };
    let res = tokio::task::spawn_blocking(move || -> Result<(), crate::config::ConfigError> {
        let mut cfg = if path.exists() {
            let contents = std::fs::read_to_string(&path)?;
            toml::from_str::<crate::config::Config>(&contents)?
        } else {
            crate::config::Config::default()
        };
        cfg.audio_router.enabled = enabled;
        cfg.save_to(&path)
    })
    .await;
    match res {
        Ok(Ok(())) => info!(enabled, "Persisted audio_router.enabled to config.toml"),
        Ok(Err(e)) => warn!(error = %e, "Failed to persist audio_router.enabled to config.toml"),
        Err(e) => warn!(error = %e, "Config persistence task panicked"),
    }
}

fn compute_active_output(
    target_is_active: bool,
    sink_ok: bool,
    has_port: bool,
    port_switch_ok: bool,
) -> bool {
    if !sink_ok {
        return false;
    }
    if has_port && !target_is_active {
        return port_switch_ok;
    }
    true
}

#[allow(dead_code)]
pub fn get_router_state() -> Arc<AudioRouterState> {
    Arc::clone(&ROUTER_STATE)
}

/// Retrieves the cached status without executing pactl commands.
#[allow(dead_code)]
pub async fn get_cached_status() -> AudioRoutingStatus {
    let lock = ROUTER_STATE.last_status.lock().await;
    if let Some(ref status) = *lock {
        status.clone()
    } else {
        AudioRoutingStatus {
            enabled: ROUTER_STATE.is_enabled(),
            is_connected: false,
            device_name: None,
            sink_name: None,
            device_type: Some("none".to_string()),
            is_active_output: false,
            check_interval_secs: ROUTER_STATE.get_check_interval_secs(),
        }
    }
}

/// Dispatches an event payload containing the audio routing state to all connected clients.
async fn broadcast_routing_state(status: &AudioRoutingStatus) {
    let lock = STATE_WATCH.lock().await;
    if let Some(watch) = lock.as_ref() {
        watch.publish_audio_routing(status.clone());
    }
}

/// Parses pactl output to find target output devices (Bluetooth, USB, and 3.5mm wired headphones).
pub fn parse_target_devices_from_pactl_output(
    output: &str,
    default_sink: Option<&str>,
) -> Vec<DetectedTargetDevice> {
    let mut devices = Vec::new();

    let mut current_name: Option<String> = None;
    let mut current_description: Option<String> = None;
    let mut is_bluetooth = false;
    let mut is_usb = false;
    let mut in_ports_section = false;
    let mut active_port: Option<String> = None;
    let mut headphone_port: Option<String> = None;

    let flush_current = |devices: &mut Vec<DetectedTargetDevice>,
                         name: &mut Option<String>,
                         desc: &mut Option<String>,
                         is_bt: &mut bool,
                         is_u: &mut bool,
                         in_ports: &mut bool,
                         act_port: &mut Option<String>,
                         hp_port: &mut Option<String>| {
        if let Some(n) = name.take() {
            let description = desc.take().unwrap_or_else(|| n.clone());
            let is_default = default_sink == Some(n.as_str());

            if *is_bt || n.starts_with("bluez_output.") {
                devices.push(DetectedTargetDevice {
                    name: n,
                    description,
                    device_type: AudioDeviceType::Bluetooth,
                    port: None,
                    is_active: is_default,
                });
            } else if *is_u || n.starts_with("alsa_output.usb-") {
                devices.push(DetectedTargetDevice {
                    name: n,
                    description,
                    device_type: AudioDeviceType::Usb,
                    port: None,
                    is_active: is_default,
                });
            } else if let Some(hp) = hp_port.take() {
                let is_active = is_default && act_port.as_deref() == Some(hp.as_str());
                let label = if description.is_empty() || description == "Built-in Audio" {
                    "Wired Headphones (3.5mm Jack)".to_string()
                } else {
                    format!("{description} (3.5mm Jack)")
                };
                devices.push(DetectedTargetDevice {
                    name: n,
                    description: label,
                    device_type: AudioDeviceType::Wired,
                    port: Some(hp),
                    is_active,
                });
            }
        }

        *desc = None;
        *is_bt = false;
        *is_u = false;
        *in_ports = false;
        *act_port = None;
        *hp_port = None;
    };

    for line in output.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with("Sink #") {
            flush_current(
                &mut devices,
                &mut current_name,
                &mut current_description,
                &mut is_bluetooth,
                &mut is_usb,
                &mut in_ports_section,
                &mut active_port,
                &mut headphone_port,
            );
        } else if trimmed.starts_with("Name: ") {
            in_ports_section = false;
            current_name = Some(trimmed.trim_start_matches("Name: ").trim().to_string());
        } else if trimmed.starts_with("Description: ") {
            in_ports_section = false;
            current_description =
                Some(trimmed.trim_start_matches("Description: ").trim().to_string());
        } else if trimmed.contains("device.bus = \"bluetooth\"")
            || trimmed.contains("device.api = \"bluez5\"")
            || trimmed.contains("api.bluez5.connection = \"connected\"")
        {
            is_bluetooth = true;
        } else if trimmed.contains("device.bus = \"usb\"") {
            is_usb = true;
        } else if trimmed == "Ports:" {
            in_ports_section = true;
        } else if trimmed.starts_with("Active Port: ") {
            in_ports_section = false;
            active_port = Some(
                trimmed
                    .trim_start_matches("Active Port: ")
                    .trim()
                    .to_string(),
            );
        } else if trimmed == "Properties:" || trimmed == "Formats:" {
            in_ports_section = false;
        } else if in_ports_section {
            // Port entries are indented strictly deeper than the `Ports:` header (usually 2 tabs).
            if !line.starts_with("\t\t") && !line.starts_with("  ") {
                in_ports_section = false;
                continue;
            }
            if trimmed.contains("headphone") || trimmed.contains("Headphone") {
                // Check for jack sense: available vs not available
                if trimmed.contains("available") && !trimmed.contains("not available") {
                    let port_name = trimmed.split(':').next().unwrap_or("").trim();
                    if !port_name.is_empty() {
                        headphone_port = Some(port_name.to_string());
                    }
                }
            }
        }
    }

    flush_current(
        &mut devices,
        &mut current_name,
        &mut current_description,
        &mut is_bluetooth,
        &mut is_usb,
        &mut in_ports_section,
        &mut active_port,
        &mut headphone_port,
    );

    devices
}

/// Selects the preferred target audio device according to hierarchy:
/// 1. Bluetooth devices (Primary wireless accessory)
/// 2. USB audio devices (Dedicated external headset / DAC)
/// 3. 3.5mm Wired Headphones (Analog jack sense available)
pub fn select_preferred_target(devices: &[DetectedTargetDevice]) -> Option<&DetectedTargetDevice> {
    if let Some(bt) = devices.iter().find(|d| d.device_type == AudioDeviceType::Bluetooth) {
        return Some(bt);
    }
    if let Some(usb) = devices.iter().find(|d| d.device_type == AudioDeviceType::Usb) {
        return Some(usb);
    }
    if let Some(wired) = devices.iter().find(|d| d.device_type == AudioDeviceType::Wired) {
        return Some(wired);
    }
    None
}

/// Queries pactl to get all currently connected audio target devices.
pub async fn get_target_audio_devices() -> (Vec<DetectedTargetDevice>, Option<String>) {
    let default_sink = get_default_sink().await;
    let output = match Command::new("pactl").args(["list", "sinks"]).output().await {
        Ok(out) if out.status.success() => String::from_utf8_lossy(&out.stdout).to_string(),
        _ => {
            if let Ok(out) = Command::new("pactl")
                .args(["list", "short", "sinks"])
                .output()
                .await
            {
                String::from_utf8_lossy(&out.stdout).to_string()
            } else {
                return (Vec::new(), default_sink);
            }
        }
    };

    let devices = parse_target_devices_from_pactl_output(&output, default_sink.as_deref());
    (devices, default_sink)
}

/// Decides whether auto-routing should switch the default sink for `target_key`.
/// Auto-routes only when a *new* target connects/becomes available (or when forced),
/// so manual sink switches in `pavucontrol`/DMS are respected instead of clobbered.
fn should_auto_route_target(
    enabled: bool,
    force: bool,
    target_key: &(String, Option<String>),
    last_seen_target_key: &Option<(String, Option<String>)>,
) -> bool {
    if force {
        return true;
    }
    enabled && last_seen_target_key.as_ref() != Some(target_key)
}

/// Evaluates the current PipeWire graph (or `pactl` fallback when disconnected)
/// and updates routing state. When `force_route` is `false`, manual default-sink
/// overrides are preserved as long as the same target device stays connected.
async fn evaluate_snapshot(
    devices: Vec<DetectedTargetDevice>,
    default_sink: Option<String>,
    last_seen_target_key: &mut Option<(String, Option<String>)>,
    force_route: bool,
) -> AudioRoutingStatus {
    let enabled = ROUTER_STATE.is_enabled();
    let interval = ROUTER_STATE.get_check_interval_secs();

    let target = select_preferred_target(&devices);

    let status = if let Some(target) = target {
        {
            let mut s_sink = ROUTER_STATE.stored_sink.lock().await;
            *s_sink = Some(target.name.clone());
            let mut s_dev = ROUTER_STATE.stored_device.lock().await;
            *s_dev = Some(target.description.clone());
            let mut s_type = ROUTER_STATE.stored_device_type.lock().await;
            *s_type = Some(target.device_type.as_str().to_string());
        }

        let target_key = (target.name.clone(), target.port.clone());
        let is_already_default = default_sink.as_deref() == Some(target.name.as_str());
        let should_switch = should_auto_route_target(enabled, force_route, &target_key, last_seen_target_key);
        *last_seen_target_key = Some(target_key);

        let mut is_active_output = target.is_active;

        if should_switch {
            let mut sink_ok = is_already_default;
            if !is_already_default {
                info!(
                    device = %target.description,
                    sink = %target.name,
                    device_type = target.device_type.as_str(),
                    "Audio target connected; auto-routing output"
                );
                let pw_res = {
                    let guard = PW_MONITOR.lock().await;
                    guard.as_ref().map(|m| m.set_default_sink(&target.name))
                };
                let switch_res = match pw_res {
                    Some(Ok(())) => Ok(()),
                    Some(Err(_)) | None => switch_to_sink(&target.name).await,
                };
                match switch_res {
                    Ok(()) => {
                        sink_ok = true;
                        info!(
                            device = %target.description,
                            sink = %target.name,
                            "Successfully auto-routed audio output to target sink"
                        );
                    }
                    Err(err) => {
                        warn!(
                            device = %target.description,
                            sink = %target.name,
                            error = %err,
                            "Failed to auto-route audio output to target sink"
                        );
                    }
                }
            }

            let mut port_switch_ok = false;
            if let Some(ref port) = target.port {
                if !target.is_active {
                    info!(
                        sink = %target.name,
                        port = %port,
                        "Ensuring active port for wired headphones"
                    );
                    match switch_to_port(&target.name, port).await {
                        Ok(()) => port_switch_ok = true,
                        Err(err) => {
                            warn!(
                                sink = %target.name,
                                port = %port,
                                error = %err,
                                "Failed to switch wired headphone port"
                            );
                        }
                    }
                }
            }

            is_active_output = compute_active_output(
                target.is_active,
                sink_ok,
                target.port.is_some(),
                port_switch_ok,
            );
        }

        AudioRoutingStatus {
            enabled,
            is_connected: true,
            device_name: Some(target.description.clone()),
            sink_name: Some(target.name.clone()),
            device_type: Some(target.device_type.as_str().to_string()),
            is_active_output,
            check_interval_secs: interval,
        }
    } else {
        *last_seen_target_key = None;
        let stored_device = ROUTER_STATE.stored_device.lock().await.clone();
        let stored_type = ROUTER_STATE.stored_device_type.lock().await.clone();
        AudioRoutingStatus {
            enabled,
            is_connected: false,
            device_name: stored_device,
            sink_name: None,
            device_type: stored_type.or(Some("none".to_string())),
            is_active_output: false,
            check_interval_secs: interval,
        }
    };

    {
        let mut last = ROUTER_STATE.last_status.lock().await;
        *last = Some(status.clone());
    }

    crate::runtime_state::set_headphone_active(status.is_active_output);
    broadcast_routing_state(&status).await;
    status
}

/// Checks device connectivity (Bluetooth, USB, or 3.5mm Wired) and automatically routes output if enabled.
pub async fn check_and_route() -> AudioRoutingStatus {
    let pw_snap = {
        let guard = PW_MONITOR.lock().await;
        guard.as_ref().map(|m| m.snapshot()).filter(|s| s.connected)
    };
    let (devices, default_sink) = match pw_snap {
        Some(snap) => (snap.target_devices(), snap.default_sink),
        None => get_target_audio_devices().await,
    };
    let mut last_seen = None;
    evaluate_snapshot(devices, default_sink, &mut last_seen, true).await
}

/// Runs the event-driven PipeWire audio routing monitor worker.
/// Zero idle polling: reacts immediately to device hotplug, jack sense, and default-sink changes.
pub async fn run_audio_router_worker(
    state_watch: crate::channels::StateWatchers,
    pw_monitor: Arc<super::pipewire_monitor::PipeWireMonitor>,
) {
    set_state_watcher(state_watch).await;
    set_pipewire_monitor(Arc::clone(&pw_monitor)).await;
    ROUTER_STATE.set_check_interval_secs(0);
    info!("Started event-driven PipeWire audio routing worker (zero subprocess polling)");

    let mut rx = pw_monitor.subscribe();
    let mut last_seen_target_key: Option<(String, Option<String>)> = None;

    // Publish initial snapshot once PipeWire connects, then react strictly on graph changes.
    loop {
        if rx.changed().await.is_err() {
            break;
        }
        let snap = rx.borrow_and_update().clone();
        if !snap.connected {
            continue;
        }
        evaluate_snapshot(
            snap.target_devices(),
            snap.default_sink,
            &mut last_seen_target_key,
            false,
        )
        .await;
    }
}

/// Action: Toggle auto audio routing on/off.
pub async fn toggle_auto_route(params: &serde_json::Value) -> Result<String, String> {
    let new_enabled = if let Some(val) = params.get("enabled").and_then(|v| v.as_bool()) {
        ROUTER_STATE.set_enabled(val);
        val
    } else if let Some(val) = params
        .get("params")
        .and_then(|p| p.get("enabled"))
        .and_then(|v| v.as_bool())
    {
        ROUTER_STATE.set_enabled(val);
        val
    } else {
        ROUTER_STATE.toggle_enabled()
    };

    info!(enabled = new_enabled, "Toggled auto audio routing");
    persist_enabled_state(new_enabled).await;
    let status = check_and_route().await;
    serde_json::to_string(&status).map_err(|e| format!("Serialization error: {e}"))
}

/// Action: Force switch audio output to preferred connected device (Bluetooth, USB, or Wired) now.
pub async fn route_to_target_device_now() -> Result<String, String> {
    let (devices, _) = get_target_audio_devices().await;
    let target = select_preferred_target(&devices)
        .ok_or_else(|| "No Bluetooth or wired audio device connected".to_string())?;

    switch_to_sink(&target.name).await?;
    if let Some(ref port) = target.port {
        let _ = switch_to_port(&target.name, port).await;
    }

    let status = check_and_route().await;
    serde_json::to_string(&status).map_err(|e| format!("Serialization error: {e}"))
}

/// Backwards compatibility alias for route_to_target_device_now.
#[allow(dead_code)]
pub async fn route_to_bluetooth_now() -> Result<String, String> {
    route_to_target_device_now().await
}

/// Action: Get current audio routing state.
pub async fn get_auto_route_state() -> Result<String, String> {
    let status = check_and_route().await;
    serde_json::to_string(&status).map_err(|e| format!("Serialization error: {e}"))
}

/// Parses the full text output of `pactl list sinks` to identify connected Bluetooth audio sinks.
pub fn parse_sinks_from_pactl_output(output: &str) -> Vec<BluetoothAudioSink> {
    let mut sinks = Vec::new();
    let mut current_name: Option<String> = None;
    let mut current_description: Option<String> = None;
    let mut current_mac: Option<String> = None;
    let mut is_bluetooth = false;

    let flush_current = |sinks: &mut Vec<BluetoothAudioSink>,
                         name: &mut Option<String>,
                         desc: &mut Option<String>,
                         mac: &mut Option<String>,
                         is_bt: &mut bool| {
        if let Some(n) = name.take() {
            let is_bt_sink = *is_bt || n.starts_with("bluez_output.");
            if is_bt_sink {
                let d = desc.take().unwrap_or_else(|| n.clone());
                sinks.push(BluetoothAudioSink {
                    name: n,
                    description: d,
                    mac_address: mac.take(),
                });
            }
        }
        *desc = None;
        *mac = None;
        *is_bt = false;
    };

    for line in output.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with("Sink #") {
            flush_current(
                &mut sinks,
                &mut current_name,
                &mut current_description,
                &mut current_mac,
                &mut is_bluetooth,
            );
        } else if trimmed.starts_with("Name: ") {
            current_name = Some(trimmed.trim_start_matches("Name: ").trim().to_string());
        } else if trimmed.starts_with("Description: ") {
            current_description =
                Some(trimmed.trim_start_matches("Description: ").trim().to_string());
        } else if trimmed.contains("device.bus = \"bluetooth\"")
            || trimmed.contains("device.api = \"bluez5\"")
            || trimmed.contains("api.bluez5.connection = \"connected\"")
        {
            is_bluetooth = true;
        } else if trimmed.starts_with("device.string = ") {
            let addr = trimmed
                .trim_start_matches("device.string = ")
                .trim_matches('"')
                .trim();
            if addr.contains(':') {
                current_mac = Some(addr.to_string());
            }
        } else if trimmed.starts_with("api.bluez5.address = ") {
            let addr = trimmed
                .trim_start_matches("api.bluez5.address = ")
                .trim_matches('"')
                .trim();
            if addr.contains(':') {
                current_mac = Some(addr.to_string());
            }
        }
    }

    flush_current(
        &mut sinks,
        &mut current_name,
        &mut current_description,
        &mut current_mac,
        &mut is_bluetooth,
    );

    sinks
}

/// Queries `pactl list sinks` to get all currently connected Bluetooth audio sinks.
#[allow(dead_code)]
pub async fn get_bluetooth_sinks() -> Vec<BluetoothAudioSink> {
    let output = match Command::new("pactl").args(["list", "sinks"]).output().await {
        Ok(out) if out.status.success() => String::from_utf8_lossy(&out.stdout).to_string(),
        _ => {
            if let Ok(out) = Command::new("pactl")
                .args(["list", "short", "sinks"])
                .output()
                .await
            {
                String::from_utf8_lossy(&out.stdout).to_string()
            } else {
                return Vec::new();
            }
        }
    };

    let mut sinks = parse_sinks_from_pactl_output(&output);

    if sinks.is_empty() {
        for line in output.lines() {
            let parts: Vec<&str> = line.split_whitespace().collect();
            if parts.len() >= 2 && parts[1].starts_with("bluez_output.") {
                sinks.push(BluetoothAudioSink {
                    name: parts[1].to_string(),
                    description: parts[1].to_string(),
                    mac_address: None,
                });
            }
        }
    }

    sinks
}

/// Retrieves the name of the current default PipeWire audio sink.
pub async fn get_default_sink() -> Option<String> {
    let out = Command::new("pactl")
        .args(["get-default-sink"])
        .output()
        .await
        .ok()?;

    if out.status.success() {
        let name = String::from_utf8_lossy(&out.stdout).trim().to_string();
        if !name.is_empty() {
            return Some(name);
        }
    }
    None
}

/// Atomically switches the system default audio sink to the specified sink name.
pub async fn switch_to_sink(sink_name: &str) -> Result<(), String> {
    let output = Command::new("pactl")
        .args(["set-default-sink", sink_name])
        .output()
        .await
        .map_err(|e| format!("Failed to execute pactl set-default-sink: {e}"))?;

    if output.status.success() {
        info!(sink = %sink_name, "Switched system default audio sink");
        Ok(())
    } else {
        let stderr = String::from_utf8_lossy(&output.stderr).to_string();
        warn!(sink = %sink_name, error = %stderr, "Failed to switch default audio sink via pactl");
        Err(stderr)
    }
}

/// Switches a sink's active port (e.g. analog-output-headphones).
pub async fn switch_to_port(sink_name: &str, port_name: &str) -> Result<(), String> {
    let output = Command::new("pactl")
        .args(["set-sink-port", sink_name, port_name])
        .output()
        .await
        .map_err(|e| format!("Failed to execute pactl set-sink-port: {e}"))?;

    if output.status.success() {
        info!(sink = %sink_name, port = %port_name, "Switched sink active port");
        Ok(())
    } else {
        let stderr = String::from_utf8_lossy(&output.stderr).to_string();
        warn!(sink = %sink_name, port = %port_name, error = %stderr, "Failed to switch sink port via pactl");
        Err(stderr)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const MOCK_BT_OUTPUT: &str = r#"
Sink #72
	State: SUSPENDED
	Name: alsa_output.platform-snd_aloop.0.analog-stereo
	Description: Loopback Analog Stereo
	Driver: PipeWire
	Properties:
		device.icon_name = "audio-card-analog"
		media.class = "Audio/Sink"

Sink #316
	State: RUNNING
	Name: bluez_output.6E_72_6B_11_72_3C.1
	Description: Rockerz 370
	Driver: PipeWire
	Properties:
		device.bus = "bluetooth"
		device.string = "6E:72:6B:11:72_3C"
		device.alias = "Rockerz 370"
		media.class = "Audio/Sink"
		api.bluez5.address = "6E:72:6B:11:72:3C"
		api.bluez5.connection = "connected"
"#;

    const MOCK_WIRED_OUTPUT: &str = r#"
Sink #112
	State: RUNNING
	Name: alsa_output.pci-0000_00_1f.3.analog-stereo
	Description: Built-in Audio
	Driver: PipeWire
	Ports:
		analog-output-speaker: Speakers (type: Speaker, priority: 10000, availability group: Legacy 3, not available)
		analog-output-headphones: Headphones (type: Headphones, priority: 9900, availability group: Legacy 4, available)
	Active Port: analog-output-headphones
"#;

    const MOCK_WIRED_UNPLUGGED_OUTPUT: &str = r#"
Sink #112
	State: RUNNING
	Name: alsa_output.pci-0000_00_1f.3.analog-stereo
	Description: Built-in Audio
	Driver: PipeWire
	Ports:
		analog-output-speaker: Speakers (type: Speaker, priority: 10000, availability group: Legacy 3, available)
		analog-output-headphones: Headphones (type: Headphones, priority: 9900, availability group: Legacy 4, not available)
	Active Port: analog-output-speaker
"#;

    const MOCK_USB_OUTPUT: &str = r#"
Sink #150
	State: RUNNING
	Name: alsa_output.usb-046d_Logitech_USB_Headset-00.analog-stereo
	Description: Logitech USB Headset
	Driver: PipeWire
	Properties:
		device.bus = "usb"
"#;

    #[test]
    fn test_parse_sinks_finds_bluetooth_device() {
        let sinks = parse_sinks_from_pactl_output(MOCK_BT_OUTPUT);
        assert_eq!(sinks.len(), 1);
        let sink = &sinks[0];
        assert_eq!(sink.name, "bluez_output.6E_72_6B_11_72_3C.1");
        assert_eq!(sink.description, "Rockerz 370");
        assert_eq!(sink.mac_address.as_deref(), Some("6E:72:6B:11:72:3C"));
    }

    #[test]
    fn test_parse_target_devices_finds_wired_headphones() {
        let devices = parse_target_devices_from_pactl_output(
            MOCK_WIRED_OUTPUT,
            Some("alsa_output.pci-0000_00_1f.3.analog-stereo"),
        );
        assert_eq!(devices.len(), 1);
        let dev = &devices[0];
        assert_eq!(dev.name, "alsa_output.pci-0000_00_1f.3.analog-stereo");
        assert_eq!(dev.device_type, AudioDeviceType::Wired);
        assert_eq!(dev.port.as_deref(), Some("analog-output-headphones"));
        assert!(dev.is_active);
    }

    #[test]
    fn test_parse_target_devices_ignores_unplugged_wired_headphones() {
        let devices = parse_target_devices_from_pactl_output(
            MOCK_WIRED_UNPLUGGED_OUTPUT,
            Some("alsa_output.pci-0000_00_1f.3.analog-stereo"),
        );
        assert!(devices.is_empty());
    }

    #[test]
    fn test_parse_target_devices_ignores_headphone_outside_ports_section() {
        let mock = r#"
Sink #112
	State: RUNNING
	Name: alsa_output.pci-0000_00_1f.3.analog-stereo
	Description: Built-in Audio
	Driver: PipeWire
	Ports:
		analog-output-speaker: Speakers (type: Speaker, priority: 10000, available)
		analog-output-headphones: Headphones (type: Headphones, priority: 9900, not available)
	Active Port: analog-output-speaker
	Properties:
		device.description = "Headphones available"
		node.description = "headphone jack available"
"#;
        let devices = parse_target_devices_from_pactl_output(
            mock,
            Some("alsa_output.pci-0000_00_1f.3.analog-stereo"),
        );
        assert!(devices.is_empty(), "Properties mentioning headphones must not match Ports:");
    }

    #[test]
    fn test_compute_active_output_requires_port_switch_success() {
        assert!(!compute_active_output(false, false, false, false));
        assert!(compute_active_output(false, true, false, false));
        assert!(compute_active_output(true, true, true, false));
        assert!(!compute_active_output(false, true, true, false));
        assert!(compute_active_output(false, true, true, true));
        assert!(!compute_active_output(false, false, true, true));
    }

    #[test]
    fn test_should_auto_route_preserves_manual_override() {
        let bt = ("bluez_output.AA.1".to_string(), None);
        let wired = (
            "alsa_output.pci-0000_00_1f.3.analog-stereo".to_string(),
            Some("analog-output-headphones".to_string()),
        );
        // New target connects -> auto-routes once
        assert!(should_auto_route_target(true, false, &bt, &None));
        // Same target stays connected after manual sink switch -> must NOT override
        assert!(!should_auto_route_target(true, false, &bt, &Some(bt.clone())));
        // Different target connects -> auto-routes
        assert!(should_auto_route_target(true, false, &wired, &Some(bt.clone())));
        // Disabled -> never auto-routes unless forced
        assert!(!should_auto_route_target(false, false, &bt, &None));
        assert!(should_auto_route_target(false, true, &bt.clone(), &Some(bt)));
    }

    #[test]
    fn test_parse_target_devices_finds_usb_device() {
        let devices = parse_target_devices_from_pactl_output(
            MOCK_USB_OUTPUT,
            Some("alsa_output.usb-046d_Logitech_USB_Headset-00.analog-stereo"),
        );
        assert_eq!(devices.len(), 1);
        let dev = &devices[0];
        assert_eq!(dev.device_type, AudioDeviceType::Usb);
        assert_eq!(dev.description, "Logitech USB Headset");
        assert!(dev.is_active);
    }

    #[test]
    fn test_target_priority_bluetooth_over_wired() {
        let combined = format!("{}\n{}", MOCK_BT_OUTPUT, MOCK_WIRED_OUTPUT);
        let devices = parse_target_devices_from_pactl_output(&combined, None);
        assert_eq!(devices.len(), 2);
        let preferred = select_preferred_target(&devices).expect("Should pick target");
        assert_eq!(preferred.device_type, AudioDeviceType::Bluetooth);
        assert_eq!(preferred.description, "Rockerz 370");
    }

    #[test]
    fn test_target_priority_wired_when_no_bluetooth() {
        let devices = parse_target_devices_from_pactl_output(MOCK_WIRED_OUTPUT, None);
        let preferred = select_preferred_target(&devices).expect("Should pick target");
        assert_eq!(preferred.device_type, AudioDeviceType::Wired);
    }

    #[test]
    fn test_default_interval_constant() {
        assert_eq!(DEFAULT_ROUTING_CHECK_INTERVAL_SECS, 5);
    }

    #[test]
    fn test_audio_router_state_toggle_and_interval() {
        let state = AudioRouterState::new(DEFAULT_ROUTING_CHECK_INTERVAL_SECS);
        assert!(state.is_enabled());
        assert_eq!(state.get_check_interval_secs(), 5);

        let toggled = state.toggle_enabled();
        assert!(!toggled);
        assert!(!state.is_enabled());

        state.set_enabled(true);
        assert!(state.is_enabled());

        state.set_check_interval_secs(10);
        assert_eq!(state.get_check_interval_secs(), 10);
    }

    #[test]
    fn test_audio_routing_status_serialization() {
        let status = AudioRoutingStatus {
            enabled: true,
            is_connected: true,
            device_name: Some("Wired Headphones (3.5mm Jack)".to_string()),
            sink_name: Some("alsa_output.pci-0000_00_1f.3.analog-stereo".to_string()),
            device_type: Some("wired".to_string()),
            is_active_output: true,
            check_interval_secs: 5,
        };

        let json = serde_json::to_string(&status).expect("Serialization failed");
        assert!(json.contains("\"enabled\":true"));
        assert!(json.contains("\"device_type\":\"wired\""));
        assert!(json.contains("\"check_interval_secs\":5"));

        let deserialized: AudioRoutingStatus =
            serde_json::from_str(&json).expect("Deserialization failed");
        assert_eq!(deserialized, status);
    }
}

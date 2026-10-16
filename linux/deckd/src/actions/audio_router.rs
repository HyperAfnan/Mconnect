use serde::{Deserialize, Serialize};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, LazyLock};
use tokio::process::Command;
use tokio::sync::{broadcast, Mutex};
use tracing::{info, warn};

use crate::protocol::WireMessage;

/// Default background verification interval for auto audio routing.
/// Centralized variable for easy configuration or future tuning.
pub const DEFAULT_ROUTING_CHECK_INTERVAL_SECS: u64 = 60;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct BluetoothAudioSink {
    pub name: String,
    pub description: String,
    pub mac_address: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct AudioRoutingStatus {
    pub enabled: bool,
    pub is_connected: bool,
    pub device_name: Option<String>,
    pub sink_name: Option<String>,
    pub is_active_output: bool,
    pub check_interval_secs: u64,
}

pub struct AudioRouterState {
    pub enabled: AtomicBool,
    pub check_interval_secs: AtomicU64,
    pub stored_sink: Mutex<Option<String>>,
    pub stored_device: Mutex<Option<String>>,
    pub last_status: Mutex<Option<AudioRoutingStatus>>,
}

impl AudioRouterState {
    pub fn new(interval_secs: u64) -> Self {
        Self {
            enabled: AtomicBool::new(true),
            check_interval_secs: AtomicU64::new(interval_secs),
            stored_sink: Mutex::new(None),
            stored_device: Mutex::new(None),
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

static EVENT_TX: LazyLock<Arc<Mutex<Option<broadcast::Sender<WireMessage>>>>> =
    LazyLock::new(|| Arc::new(Mutex::new(None)));

pub async fn set_event_broadcaster(tx: broadcast::Sender<WireMessage>) {
    let mut lock = EVENT_TX.lock().await;
    *lock = Some(tx);
}

#[allow(dead_code)]
pub fn get_router_state() -> Arc<AudioRouterState> {
    Arc::clone(&ROUTER_STATE)
}

/// Retrieves the cached status without executing pactl commands.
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
            is_active_output: false,
            check_interval_secs: ROUTER_STATE.get_check_interval_secs(),
        }
    }
}

/// Dispatches an event payload containing the audio routing state to all connected clients.
async fn broadcast_routing_state(status: &AudioRoutingStatus) {
    let lock = EVENT_TX.lock().await;
    if let Some(tx) = lock.as_ref() {
        if tx.receiver_count() > 0 {
            let msg = WireMessage {
                msg_type: "event".to_string(),
                id: None,
                payload: Some(serde_json::json!({
                    "event_type": "audio_routing_state",
                    "data": status
                })),
            };
            let _ = tx.send(msg);
        }
    }
}

/// Checks Bluetooth connectivity and automatically routes output if enabled.
pub async fn check_and_route() -> AudioRoutingStatus {
    let bt_sinks = get_bluetooth_sinks().await;
    let default_sink = get_default_sink().await;
    let enabled = ROUTER_STATE.is_enabled();
    let interval = ROUTER_STATE.get_check_interval_secs();

    let status = if !bt_sinks.is_empty() {
        let primary = &bt_sinks[0];
        {
            let mut s_sink = ROUTER_STATE.stored_sink.lock().await;
            *s_sink = Some(primary.name.clone());
            let mut s_dev = ROUTER_STATE.stored_device.lock().await;
            *s_dev = Some(primary.description.clone());
        }

        let is_already_default = default_sink.as_deref() == Some(primary.name.as_str());
        let mut is_active_output = is_already_default;

        if !is_already_default && enabled {
            info!(
                device = %primary.description,
                sink = %primary.name,
                "Bluetooth audio sink connected but not default; auto-routing output"
            );
            match switch_to_sink(&primary.name).await {
                Ok(()) => {
                    is_active_output = true;
                    info!(
                        device = %primary.description,
                        sink = %primary.name,
                        "Successfully auto-routed audio output to Bluetooth device"
                    );
                }
                Err(err) => {
                    warn!(
                        device = %primary.description,
                        sink = %primary.name,
                        error = %err,
                        "Failed to auto-route audio output to Bluetooth device"
                    );
                }
            }
        }

        AudioRoutingStatus {
            enabled,
            is_connected: true,
            device_name: Some(primary.description.clone()),
            sink_name: Some(primary.name.clone()),
            is_active_output,
            check_interval_secs: interval,
        }
    } else {
        let stored_device = ROUTER_STATE.stored_device.lock().await.clone();
        AudioRoutingStatus {
            enabled,
            is_connected: false,
            device_name: stored_device,
            sink_name: None,
            is_active_output: false,
            check_interval_secs: interval,
        }
    };

    {
        let mut last = ROUTER_STATE.last_status.lock().await;
        *last = Some(status.clone());
    }

    broadcast_routing_state(&status).await;
    status
}

/// Runs the background periodic audio routing monitor.
pub async fn run_audio_router_worker(
    event_tx: broadcast::Sender<WireMessage>,
    interval_secs: u64,
) {
    set_event_broadcaster(event_tx).await;
    ROUTER_STATE.set_check_interval_secs(interval_secs);
    info!(
        interval_secs = interval_secs,
        "Started Bluetooth auto audio routing monitor worker"
    );

    let mut interval = tokio::time::interval(std::time::Duration::from_secs(interval_secs));
    loop {
        interval.tick().await;
        check_and_route().await;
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

    info!(enabled = new_enabled, "Toggled Bluetooth auto audio routing");
    let status = check_and_route().await;
    serde_json::to_string(&status).map_err(|e| format!("Serialization error: {e}"))
}

/// Action: Force switch audio output to connected Bluetooth device now.
pub async fn route_to_bluetooth_now() -> Result<String, String> {
    let bt_sinks = get_bluetooth_sinks().await;
    if bt_sinks.is_empty() {
        let err = "No Bluetooth audio device connected".to_string();
        warn!("{}", err);
        return Err(err);
    }

    let primary = &bt_sinks[0];
    switch_to_sink(&primary.name).await?;
    let status = check_and_route().await;
    serde_json::to_string(&status).map_err(|e| format!("Serialization error: {e}"))
}

/// Action: Get current Bluetooth audio routing state.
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
pub async fn get_bluetooth_sinks() -> Vec<BluetoothAudioSink> {
    let output = match Command::new("pactl").args(["list", "sinks"]).output().await {
        Ok(out) if out.status.success() => String::from_utf8_lossy(&out.stdout).to_string(),
        _ => {
            // Fallback to pactl list short sinks if full list failed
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

    // If full parsing did not find any but short lines have bluez_output, capture them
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
        .map_err(|e| format!("Failed to execute pactl: {e}"))?;

    if output.status.success() {
        info!(sink = %sink_name, "Switched system default audio sink");
        Ok(())
    } else {
        let stderr = String::from_utf8_lossy(&output.stderr).to_string();
        warn!(sink = %sink_name, error = %stderr, "Failed to switch default audio sink via pactl");
        Err(stderr)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const MOCK_PACTL_OUTPUT: &str = r#"
Sink #72
	State: SUSPENDED
	Name: alsa_output.platform-snd_aloop.0.analog-stereo
	Description: Loopback Analog Stereo
	Driver: PipeWire
	Sample Specification: s32le 2ch 48000Hz
	Properties:
		device.icon_name = "audio-card-analog"
		media.class = "Audio/Sink"

Sink #74
	State: SUSPENDED
	Name: alsa_output.pci-0000_00_1f.3.analog-stereo
	Description: Built-in Audio Analog Stereo
	Driver: PipeWire
	Sample Specification: s32le 2ch 48000Hz
	Properties:
		device.bus = "pci"
		device.icon_name = "audio-card-analog"
		media.class = "Audio/Sink"

Sink #316
	State: RUNNING
	Name: bluez_output.6E_72_6B_11_72_3C.1
	Description: Rockerz 370
	Driver: PipeWire
	Sample Specification: s16le 2ch 48000Hz
	Properties:
		device.bus = "bluetooth"
		device.string = "6E:72:6B:11:72_3C"
		device.alias = "Rockerz 370"
		media.class = "Audio/Sink"
		api.bluez5.address = "6E:72:6B:11:72:3C"
		api.bluez5.connection = "connected"
"#;

    #[test]
    fn test_parse_sinks_finds_bluetooth_device() {
        let sinks = parse_sinks_from_pactl_output(MOCK_PACTL_OUTPUT);
        assert_eq!(sinks.len(), 1);
        let sink = &sinks[0];
        assert_eq!(sink.name, "bluez_output.6E_72_6B_11_72_3C.1");
        assert_eq!(sink.description, "Rockerz 370");
        assert_eq!(sink.mac_address.as_deref(), Some("6E:72:6B:11:72:3C"));
    }

    #[test]
    fn test_parse_sinks_empty_on_no_bluetooth() {
        let no_bt = r#"
Sink #74
	State: SUSPENDED
	Name: alsa_output.pci-0000_00_1f.3.analog-stereo
	Description: Built-in Audio Analog Stereo
"#;
        let sinks = parse_sinks_from_pactl_output(no_bt);
        assert!(sinks.is_empty());
    }

    #[test]
    fn test_default_interval_constant() {
        assert_eq!(DEFAULT_ROUTING_CHECK_INTERVAL_SECS, 60);
    }

    #[test]
    fn test_audio_router_state_toggle_and_interval() {
        let state = AudioRouterState::new(DEFAULT_ROUTING_CHECK_INTERVAL_SECS);
        assert!(state.is_enabled());
        assert_eq!(state.get_check_interval_secs(), 60);

        let toggled = state.toggle_enabled();
        assert!(!toggled);
        assert!(!state.is_enabled());

        state.set_enabled(true);
        assert!(state.is_enabled());

        state.set_check_interval_secs(30);
        assert_eq!(state.get_check_interval_secs(), 30);
    }

    #[test]
    fn test_audio_routing_status_serialization() {
        let status = AudioRoutingStatus {
            enabled: true,
            is_connected: true,
            device_name: Some("Rockerz 370".to_string()),
            sink_name: Some("bluez_output.6E_72_6B_11_72_3C.1".to_string()),
            is_active_output: true,
            check_interval_secs: 60,
        };

        let json = serde_json::to_string(&status).expect("Serialization failed");
        assert!(json.contains("\"enabled\":true"));
        assert!(json.contains("\"device_name\":\"Rockerz 370\""));
        assert!(json.contains("\"check_interval_secs\":60"));

        let deserialized: AudioRoutingStatus =
            serde_json::from_str(&json).expect("Deserialization failed");
        assert_eq!(deserialized, status);
    }
}

use std::collections::HashMap;
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::process::{Child, Command};
use tokio::sync::{mpsc, Mutex};
use tokio::task::JoinHandle;
use tracing::{info, warn};

use crate::actions::audio_router::select_preferred_target;
use crate::actions::jitter_buffer::JitterBuffer;
use crate::actions::pipewire_monitor::PipeWireMonitor;
use crate::channels::StateWatchers;
use crate::config::AudioBridgeConfig;
use crate::runtime_state::{AudioBridgeRuntimeInfo, RuntimeState};

pub const FRAME_PC_TO_PHONE: u8 = 0x02;
pub const FRAME_PHONE_TO_PC: u8 = 0x03;

pub const SAMPLE_RATE: u32 = 48_000;
pub const CHANNELS: usize = 2;
pub const FRAME_SAMPLES_PER_CH: usize = 960; // 20 ms @ 48 kHz
pub const STEREO_PCM_FRAME_BYTES: usize = FRAME_SAMPLES_PER_CH * CHANNELS * 2; // 3,840 B
pub const MIN_BITRATE_KBPS: u32 = 32;
pub const MAX_BITRATE_KBPS: u32 = 256;
pub const DEFAULT_BITRATE_KBPS: u32 = 96;
pub const OUTBOUND_QUEUE_FRAMES: usize = 8; // ~160 ms ceiling per client

const VIRTUAL_SINK_NAME: &str = "mconnect_phone_speaker";
const VIRTUAL_SINK_DESC: &str = "MConnect_Phone_Speaker";
const SILENCE_STEREO_FRAME: [u8; STEREO_PCM_FRAME_BYTES] = [0u8; STEREO_PCM_FRAME_BYTES];

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "snake_case")]
pub enum BridgeDirection {
    #[default]
    Off,
    PcToPhone,
    PhoneToPc,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
pub struct HeadsetInfo {
    pub connected: bool,
    pub device_type: String,
    pub device_name: Option<String>,
}

impl HeadsetInfo {
    pub fn none() -> Self {
        Self {
            connected: false,
            device_type: "none".to_string(),
            device_name: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct AudioBridgeState {
    pub auto_enabled: bool,
    pub active_direction: BridgeDirection,
    pub manual_override: Option<BridgeDirection>,
    pub mute_pc_speakers: bool,
    pub bitrate_kbps: u32,
    pub pc_headset: HeadsetInfo,
    pub phone_headset: HeadsetInfo,
    pub projection_ready: bool,
    pub status: String,
    pub error: Option<String>,
}

impl Default for AudioBridgeState {
    fn default() -> Self {
        Self {
            auto_enabled: true,
            active_direction: BridgeDirection::Off,
            manual_override: None,
            mute_pc_speakers: true,
            bitrate_kbps: DEFAULT_BITRATE_KBPS,
            pc_headset: HeadsetInfo::none(),
            phone_headset: HeadsetInfo::none(),
            projection_ready: false,
            status: "idle".to_string(),
            error: None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum AutoDecision {
    Off,
    PcToPhone,
    PhoneToPc,
    AwaitingProjection,
}

/// Pure routing policy: stream toward whichever side alone has a headset connected.
/// When both or neither side has a headset, stay local (`Off`) so neither side hijacks audio.
fn decide_auto_direction(
    auto_enabled: bool,
    pc_connected: bool,
    phone_connected: bool,
    projection_ready: bool,
) -> AutoDecision {
    if !auto_enabled {
        return AutoDecision::Off;
    }
    match (pc_connected, phone_connected) {
        (false, true) => AutoDecision::PcToPhone,
        (true, false) if projection_ready => AutoDecision::PhoneToPc,
        (true, false) => AutoDecision::AwaitingProjection,
        _ => AutoDecision::Off,
    }
}

/// Encapsulates a wire audio bridge frame: `[type, seq, opus_bytes...]`.
pub fn pack_bridge_frame(frame_type: u8, seq: u8, opus_bytes: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(2 + opus_bytes.len());
    out.push(frame_type);
    out.push(seq);
    out.extend_from_slice(opus_bytes);
    out
}

/// Returns `Some((frame_type, seq, opus_payload))` if `bytes` is an audio-bridge binary frame.
pub fn parse_bridge_frame(bytes: &[u8]) -> Option<(u8, u8, &[u8])> {
    let &frame_type = bytes.first()?;
    if frame_type != FRAME_PC_TO_PHONE && frame_type != FRAME_PHONE_TO_PC {
        return None;
    }
    if bytes.len() <= 2 {
        return None;
    }
    Some((frame_type, bytes[1], &bytes[2..]))
}

pub fn clamp_bitrate_kbps(raw: u32) -> u32 {
    raw.clamp(MIN_BITRATE_KBPS, MAX_BITRATE_KBPS)
}

struct ActiveCapture {
    child: Child,
    task: JoinHandle<()>,
    null_sink_module_id: Option<String>,
    saved_default_sink: Option<String>,
}

struct ActivePlayback {
    child: Child,
    stdin: Arc<Mutex<Option<tokio::process::ChildStdin>>>,
    feeder_task: JoinHandle<()>,
    decoder: Arc<Mutex<Option<opus::Decoder>>>,
    jitter_buffer: Arc<JitterBuffer>,
}

struct InnerState {
    auto_enabled: bool,
    mute_pc_speakers: bool,
    bitrate_kbps: u32,
    active_direction: BridgeDirection,
    manual_override: Option<BridgeDirection>,
    override_topology: Option<(bool, bool)>,
    pc_headset: HeadsetInfo,
    phone_headset: HeadsetInfo,
    projection_ready: bool,
    status: String,
    error: Option<String>,
}

impl Default for InnerState {
    fn default() -> Self {
        Self {
            auto_enabled: true,
            mute_pc_speakers: true,
            bitrate_kbps: DEFAULT_BITRATE_KBPS,
            active_direction: BridgeDirection::Off,
            manual_override: None,
            override_topology: None,
            pc_headset: HeadsetInfo::none(),
            phone_headset: HeadsetInfo::none(),
            projection_ready: false,
            status: "idle".to_string(),
            error: None,
        }
    }
}

impl InnerState {
    fn to_public(&self) -> AudioBridgeState {
        AudioBridgeState {
            auto_enabled: self.auto_enabled,
            active_direction: self.active_direction,
            manual_override: self.manual_override,
            mute_pc_speakers: self.mute_pc_speakers,
            bitrate_kbps: self.bitrate_kbps,
            pc_headset: self.pc_headset.clone(),
            phone_headset: self.phone_headset.clone(),
            projection_ready: self.projection_ready,
            status: self.status.clone(),
            error: self.error.clone(),
        }
    }
}

/// Owns bidirectional stereo Opus audio bridging (`PC -> Phone` and `Phone -> PC`)
/// with event-driven headset tracking and zero global singletons.
pub struct AudioBridgeService {
    inner: Mutex<InnerState>,
    capture: Mutex<Option<ActiveCapture>>,
    playback: Mutex<Option<ActivePlayback>>,
    lifecycle_lock: Mutex<()>,
    capture_running: Arc<AtomicBool>,
    playback_running: Arc<AtomicBool>,
    decode_errors: AtomicU64,
    outbound_clients: Arc<Mutex<HashMap<String, mpsc::Sender<Vec<u8>>>>>,
    pw_monitor: Mutex<Option<Arc<PipeWireMonitor>>>,
    state_watch: Mutex<Option<StateWatchers>>,
    runtime: Mutex<Option<RuntimeState>>,
    config_path: Mutex<Option<std::path::PathBuf>>,
}

impl Default for AudioBridgeService {
    fn default() -> Self {
        Self::new()
    }
}

impl AudioBridgeService {
    pub fn new() -> Self {
        Self {
            inner: Mutex::new(InnerState::default()),
            capture: Mutex::new(None),
            playback: Mutex::new(None),
            lifecycle_lock: Mutex::new(()),
            capture_running: Arc::new(AtomicBool::new(false)),
            playback_running: Arc::new(AtomicBool::new(false)),
            decode_errors: AtomicU64::new(0),
            outbound_clients: Arc::new(Mutex::new(HashMap::new())),
            pw_monitor: Mutex::new(None),
            state_watch: Mutex::new(None),
            runtime: Mutex::new(None),
            config_path: Mutex::new(None),
        }
    }

    pub async fn init(
        &self,
        config_path: std::path::PathBuf,
        cfg: &AudioBridgeConfig,
        state_watch: StateWatchers,
        pw_monitor: Arc<PipeWireMonitor>,
        runtime: RuntimeState,
    ) {
        {
            let mut inner = self.inner.lock().await;
            inner.auto_enabled = cfg.enabled;
            inner.mute_pc_speakers = cfg.mute_pc_speakers;
            inner.bitrate_kbps = clamp_bitrate_kbps(cfg.bitrate_kbps);
        }
        *self.config_path.lock().await = Some(config_path);
        *self.state_watch.lock().await = Some(state_watch);
        *self.pw_monitor.lock().await = Some(pw_monitor);
        *self.runtime.lock().await = Some(runtime);
        self.publish_state().await;
    }

    pub async fn run_worker(self: Arc<Self>, pw_monitor: Arc<PipeWireMonitor>) {
        info!("Started event-driven bidirectional audio bridge worker");
        let mut rx = pw_monitor.subscribe();
        loop {
            if rx.changed().await.is_err() {
                break;
            }
            let snap = rx.borrow_and_update().clone();
            if !snap.connected {
                continue;
            }
            let targets = snap.target_devices();
            let next_pc = match select_preferred_target(&targets) {
                Some(t) => HeadsetInfo {
                    connected: true,
                    device_type: t.device_type.as_str().to_string(),
                    device_name: Some(t.description.clone()),
                },
                None => HeadsetInfo::none(),
            };
            let changed = {
                let mut inner = self.inner.lock().await;
                if inner.pc_headset != next_pc {
                    inner.pc_headset = next_pc;
                    true
                } else {
                    false
                }
            };
            if changed {
                self.reconcile_policy().await;
            }
        }
    }

    pub async fn register_outbound_client(&self, session_id: &str) -> mpsc::Receiver<Vec<u8>> {
        let (tx, rx) = mpsc::channel(OUTBOUND_QUEUE_FRAMES);
        self.outbound_clients
            .lock()
            .await
            .insert(session_id.to_string(), tx);
        self.reconcile_policy().await;
        rx
    }

    pub async fn unregister_outbound_client(&self, session_id: &str) {
        self.outbound_clients.lock().await.remove(session_id);
    }

    pub async fn reconcile_client_disconnect(&self) {
        {
            let mut inner = self.inner.lock().await;
            inner.phone_headset = HeadsetInfo::none();
            inner.projection_ready = false;
            inner.manual_override = None;
            inner.override_topology = None;
        }
        let _ = self.stop_internal(None).await;
    }

    pub async fn shutdown(&self) {
        let _ = self.stop_internal(None).await;
    }

    pub async fn get_state(&self) -> AudioBridgeState {
        self.inner.lock().await.to_public()
    }

    async fn publish_state(&self) {
        let snap = self.inner.lock().await.to_public();
        if let Some(rt) = self.runtime.lock().await.as_ref() {
            let dir = match snap.active_direction {
                BridgeDirection::Off => "off",
                BridgeDirection::PcToPhone => "pc_to_phone",
                BridgeDirection::PhoneToPc => "phone_to_pc",
            };
            rt.set_audio_bridge_state(AudioBridgeRuntimeInfo {
                active_direction: dir.to_string(),
                auto_enabled: snap.auto_enabled,
                status: snap.status.clone(),
                pc_headset_name: snap.pc_headset.device_name.clone(),
                phone_headset_name: snap.phone_headset.device_name.clone(),
                projection_ready: snap.projection_ready,
            });
        }
        if let Some(watch) = self.state_watch.lock().await.as_ref() {
            watch.publish_audio_bridge(snap);
        }
    }

    pub async fn toggle_from_desktop(&self) -> Result<String, String> {
        let (active, pc_conn, phone_conn, proj_ready) = {
            let inner = self.inner.lock().await;
            (
                inner.active_direction,
                inner.pc_headset.connected,
                inner.phone_headset.connected,
                inner.projection_ready,
            )
        };
        if active != BridgeDirection::Off {
            self.stop_manual().await?;
            return Ok("Audio bridge stopped".to_string());
        }
        let target = if pc_conn && !phone_conn && proj_ready {
            "phone_to_pc"
        } else {
            "pc_to_phone"
        };
        self.start_manual(&serde_json::json!({ "direction": target })).await?;
        Ok(if target == "phone_to_pc" {
            "Audio bridge started (Phone → PC)".to_string()
        } else {
            "Audio bridge started (PC → Phone)".to_string()
        })
    }

    async fn persist_config(&self, enabled: bool, mute_pc_speakers: bool, bitrate_kbps: u32) {
        let Some(path) = self.config_path.lock().await.clone() else {
            return;
        };
        let res = tokio::task::spawn_blocking(move || -> Result<(), crate::config::ConfigError> {
            crate::config::Config::update_file(&path, |cfg| {
                cfg.audio_bridge.enabled = enabled;
                cfg.audio_bridge.mute_pc_speakers = mute_pc_speakers;
                cfg.audio_bridge.bitrate_kbps = bitrate_kbps;
            })
        })
        .await;
        match res {
            Ok(Ok(())) => info!(enabled, mute_pc_speakers, bitrate_kbps, "Persisted audio_bridge config"),
            Ok(Err(e)) => warn!(error = %e, "Failed to persist audio_bridge config"),
            Err(e) => warn!(error = %e, "audio_bridge config persistence task panicked"),
        }
    }

    pub async fn handle_phone_device_state(&self, params: &serde_json::Value) -> Result<String, String> {
        let connected = params.get("connected").and_then(|v| v.as_bool()).unwrap_or(false);
        let device_type = params
            .get("device_type")
            .and_then(|v| v.as_str())
            .unwrap_or(if connected { "bluetooth" } else { "none" })
            .to_string();
        let device_name = params
            .get("device_name")
            .and_then(|v| v.as_str())
            .map(|s| s.to_string());
        let projection_ready = params
            .get("projection_ready")
            .and_then(|v| v.as_bool())
            .unwrap_or(false);

        let next_phone = if connected {
            HeadsetInfo {
                connected: true,
                device_type,
                device_name,
            }
        } else {
            HeadsetInfo::none()
        };

        let changed = {
            let mut inner = self.inner.lock().await;
            let diff = inner.phone_headset != next_phone || inner.projection_ready != projection_ready;
            inner.phone_headset = next_phone;
            inner.projection_ready = projection_ready;
            diff
        };

        if changed {
            self.reconcile_policy().await;
        }
        let state = self.get_state().await;
        serde_json::to_string(&state).map_err(|e| format!("Serialization error: {e}"))
    }

    pub async fn set_mode(&self, params: &serde_json::Value) -> Result<String, String> {
        let (enabled, mute_pc, bitrate) = {
            let mut inner = self.inner.lock().await;
            if let Some(v) = params.get("auto_enabled").and_then(|v| v.as_bool()) {
                inner.auto_enabled = v;
                if v {
                    inner.manual_override = None;
                    inner.override_topology = None;
                }
            }
            if let Some(v) = params.get("mute_pc_speakers").and_then(|v| v.as_bool()) {
                inner.mute_pc_speakers = v;
            }
            if let Some(v) = params.get("bitrate_kbps").and_then(|v| v.as_u64()) {
                inner.bitrate_kbps = clamp_bitrate_kbps(v as u32);
            }
            (inner.auto_enabled, inner.mute_pc_speakers, inner.bitrate_kbps)
        };

        self.persist_config(enabled, mute_pc, bitrate).await;
        self.reconcile_policy().await;
        let state = self.get_state().await;
        serde_json::to_string(&state).map_err(|e| format!("Serialization error: {e}"))
    }

    pub async fn start_manual(&self, params: &serde_json::Value) -> Result<String, String> {
        let dir_str = params
            .get("direction")
            .and_then(|v| v.as_str())
            .ok_or_else(|| "Missing 'direction' parameter ('pc_to_phone' or 'phone_to_pc')".to_string())?;
        let direction = match dir_str {
            "pc_to_phone" => BridgeDirection::PcToPhone,
            "phone_to_pc" => BridgeDirection::PhoneToPc,
            other => return Err(format!("Unsupported audio bridge direction: {other}")),
        };

        {
            let mut inner = self.inner.lock().await;
            if let Some(v) = params.get("mute_pc_speakers").and_then(|v| v.as_bool()) {
                inner.mute_pc_speakers = v;
            }
            if let Some(v) = params.get("bitrate_kbps").and_then(|v| v.as_u64()) {
                inner.bitrate_kbps = clamp_bitrate_kbps(v as u32);
            }
            let topo = (inner.pc_headset.connected, inner.phone_headset.connected);
            inner.manual_override = Some(direction);
            inner.override_topology = Some(topo);
        }

        match direction {
            BridgeDirection::PcToPhone => self.start_pc_to_phone().await?,
            BridgeDirection::PhoneToPc => self.start_phone_to_pc().await?,
            BridgeDirection::Off => self.stop_internal(None).await?,
        }
        let state = self.get_state().await;
        serde_json::to_string(&state).map_err(|e| format!("Serialization error: {e}"))
    }

    pub async fn stop_manual(&self) -> Result<String, String> {
        {
            let mut inner = self.inner.lock().await;
            let topo = (inner.pc_headset.connected, inner.phone_headset.connected);
            inner.manual_override = Some(BridgeDirection::Off);
            inner.override_topology = Some(topo);
        }
        self.stop_internal(None).await?;
        let state = self.get_state().await;
        serde_json::to_string(&state).map_err(|e| format!("Serialization error: {e}"))
    }

    /// Evaluates auto-bridge policy when headset topology or mode changes.
    async fn reconcile_policy(&self) {
        let has_clients = !self.outbound_clients.lock().await.is_empty();
        let decision = {
            let mut inner = self.inner.lock().await;
            let current_topo = (inner.pc_headset.connected, inner.phone_headset.connected);
            if inner.override_topology.is_some() && inner.override_topology != Some(current_topo) {
                inner.manual_override = None;
                inner.override_topology = None;
            }

            if let Some(manual) = inner.manual_override {
                match manual {
                    BridgeDirection::PcToPhone => AutoDecision::PcToPhone,
                    BridgeDirection::PhoneToPc => AutoDecision::PhoneToPc,
                    BridgeDirection::Off => AutoDecision::Off,
                }
            } else if !has_clients {
                AutoDecision::Off
            } else {
                decide_auto_direction(
                    inner.auto_enabled,
                    inner.pc_headset.connected,
                    inner.phone_headset.connected,
                    inner.projection_ready,
                )
            }
        };

        let active = self.inner.lock().await.active_direction;
        match decision {
            AutoDecision::PcToPhone => {
                if active != BridgeDirection::PcToPhone {
                    if let Err(e) = self.start_pc_to_phone().await {
                        warn!(error = %e, "Auto-bridge PC -> Phone failed");
                    }
                }
            }
            AutoDecision::PhoneToPc => {
                if active != BridgeDirection::PhoneToPc {
                    if let Err(e) = self.start_phone_to_pc().await {
                        warn!(error = %e, "Auto-bridge Phone -> PC failed");
                    }
                }
            }
            AutoDecision::AwaitingProjection => {
                if active != BridgeDirection::Off {
                    let _ = self.stop_internal(None).await;
                }
                let mut inner = self.inner.lock().await;
                inner.status = "awaiting_projection".to_string();
                inner.error = None;
                drop(inner);
                self.publish_state().await;
            }
            AutoDecision::Off => {
                if active != BridgeDirection::Off {
                    let _ = self.stop_internal(None).await;
                } else {
                    let mut inner = self.inner.lock().await;
                    inner.status = "idle".to_string();
                    inner.error = None;
                    drop(inner);
                    self.publish_state().await;
                }
            }
        }
    }

    async fn start_pc_to_phone(&self) -> Result<(), String> {
        let _guard = self.lifecycle_lock.lock().await;
        self.stop_playback_locked().await;
        self.stop_capture_locked().await;

        let (mute_pc, bitrate_kbps) = {
            let inner = self.inner.lock().await;
            (inner.mute_pc_speakers, inner.bitrate_kbps)
        };

        let pw_mon = self.pw_monitor.lock().await.clone();
        let saved_default_sink = match pw_mon.as_ref() {
            Some(m) => m.snapshot().default_sink,
            None => crate::actions::audio_router::get_default_sink().await,
        };

        let (source_monitor, null_sink_module_id, saved_sink) = if mute_pc {
            match load_virtual_speaker_sink().await {
                Ok(mod_id) => {
                    let switch_res = match pw_mon.as_ref() {
                        Some(m) => m.set_default_sink(VIRTUAL_SINK_NAME).await,
                        None => crate::actions::audio_router::switch_to_sink(VIRTUAL_SINK_NAME).await,
                    };
                    if let Err(e) = switch_res {
                        let _ = unload_module(&mod_id).await;
                        let err = format!("Failed to switch default sink to {VIRTUAL_SINK_NAME}: {e}");
                        self.set_error(&err).await;
                        return Err(err);
                    }
                    (format!("{VIRTUAL_SINK_NAME}.monitor"), Some(mod_id), saved_default_sink)
                }
                Err(e) => {
                    self.set_error(&e).await;
                    return Err(e);
                }
            }
        } else {
            let sink = saved_default_sink
                .as_deref()
                .ok_or_else(|| "No active default PipeWire sink to tap".to_string())?;
            (format!("{sink}.monitor"), None, None)
        };

        let mut encoder = match opus::Encoder::new(
            SAMPLE_RATE,
            opus::Channels::Stereo,
            opus::Application::Audio,
        ) {
            Ok(mut enc) => {
                let _ = enc.set_bitrate(opus::Bitrate::Bits((bitrate_kbps * 1000) as i32));
                enc
            }
            Err(e) => {
                if let Some(mod_id) = null_sink_module_id {
                    restore_sink_and_unload(pw_mon.as_ref(), saved_sink.as_deref(), &mod_id).await;
                }
                let err = format!("Failed to initialize stereo Opus encoder: {e}");
                self.set_error(&err).await;
                return Err(err);
            }
        };

        let mut child = match Command::new("parec")
            .args([
                &format!("--device={source_monitor}"),
                "--rate=48000",
                "--channels=2",
                "--format=s16le",
                "--latency-msec=20",
            ])
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .kill_on_drop(true)
            .spawn()
        {
            Ok(c) => c,
            Err(e) => {
                if let Some(mod_id) = null_sink_module_id {
                    restore_sink_and_unload(pw_mon.as_ref(), saved_sink.as_deref(), &mod_id).await;
                }
                let err = format!("Failed to spawn parec capture: {e}");
                self.set_error(&err).await;
                return Err(err);
            }
        };

        let Some(mut stdout) = child.stdout.take() else {
            let _ = child.kill().await;
            let _ = child.wait().await;
            if let Some(mod_id) = null_sink_module_id {
                restore_sink_and_unload(pw_mon.as_ref(), saved_sink.as_deref(), &mod_id).await;
            }
            let err = "Failed to open parec stdout pipe".to_string();
            self.set_error(&err).await;
            return Err(err);
        };

        self.capture_running.store(true, Ordering::SeqCst);
        let running = Arc::clone(&self.capture_running);
        let clients = Arc::clone(&self.outbound_clients);

        let task = tokio::spawn(async move {
            let mut pcm_buf = vec![0u8; STEREO_PCM_FRAME_BYTES];
            let mut pcm_i16 = vec![0i16; FRAME_SAMPLES_PER_CH * CHANNELS];
            let mut opus_buf = vec![0u8; 1500];
            let mut seq: u8 = 0;

            while running.load(Ordering::SeqCst) {
                if stdout.read_exact(&mut pcm_buf).await.is_err() {
                    break;
                }
                for (i, chunk) in pcm_buf.chunks_exact(2).enumerate() {
                    pcm_i16[i] = i16::from_le_bytes([chunk[0], chunk[1]]);
                }
                let Ok(encoded_len) = encoder.encode(&pcm_i16, &mut opus_buf) else {
                    continue;
                };
                let packet = pack_bridge_frame(FRAME_PC_TO_PHONE, seq, &opus_buf[..encoded_len]);
                seq = seq.wrapping_add(1);

                let guard = clients.lock().await;
                for tx in guard.values() {
                    // Drop silently if a slow client's bounded queue is full to protect latency & RSS.
                    let _ = tx.try_send(packet.clone());
                }
            }
        });

        *self.capture.lock().await = Some(ActiveCapture {
            child,
            task,
            null_sink_module_id,
            saved_default_sink: saved_sink,
        });

        {
            let mut inner = self.inner.lock().await;
            inner.active_direction = BridgeDirection::PcToPhone;
            inner.status = "streaming".to_string();
            inner.error = None;
        }
        info!(source = %source_monitor, mute_pc, bitrate_kbps, "Started PC -> Phone audio bridge");
        self.publish_state().await;
        Ok(())
    }

    async fn start_phone_to_pc(&self) -> Result<(), String> {
        let _guard = self.lifecycle_lock.lock().await;
        self.stop_capture_locked().await;
        self.stop_playback_locked().await;

        let decoder = opus::Decoder::new(SAMPLE_RATE, opus::Channels::Stereo)
            .map_err(|e| format!("Failed to initialize stereo Opus decoder: {e}"))?;

        let mut child = match Command::new("pacat")
            .args([
                "--playback",
                "--rate=48000",
                "--channels=2",
                "--format=s16le",
                "--latency-msec=20",
                "--property=application.name=MConnect Audio Bridge",
            ])
            .stdin(Stdio::piped())
            .stderr(Stdio::null())
            .kill_on_drop(true)
            .spawn()
        {
            Ok(c) => c,
            Err(e) => {
                let err = format!("Failed to spawn pacat playback: {e}");
                self.set_error(&err).await;
                return Err(err);
            }
        };

        let Some(stdin) = child.stdin.take() else {
            let _ = child.kill().await;
            let _ = child.wait().await;
            let err = "Failed to open pacat stdin pipe".to_string();
            self.set_error(&err).await;
            return Err(err);
        };

        let stdin_slot = Arc::new(Mutex::new(Some(stdin)));
        let jitter_buffer = Arc::new(JitterBuffer::new(STEREO_PCM_FRAME_BYTES, 3, 8));
        let decoder_slot = Arc::new(Mutex::new(Some(decoder)));

        self.playback_running.store(true, Ordering::SeqCst);
        self.decode_errors.store(0, Ordering::SeqCst);

        let running = Arc::clone(&self.playback_running);
        let feeder_jb = Arc::clone(&jitter_buffer);
        let feeder_stdin = Arc::clone(&stdin_slot);

        let feeder_task = tokio::spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_millis(20));
            interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

            while running.load(Ordering::SeqCst) {
                interval.tick().await;
                let frame = feeder_jb.pop_frame();
                let mut stdin = {
                    let mut lock = feeder_stdin.lock().await;
                    match lock.take() {
                        Some(s) => s,
                        None => break,
                    }
                };
                let write_res = tokio::time::timeout(Duration::from_millis(50), async {
                    stdin.write_all(&frame).await?;
                    stdin.flush().await
                })
                .await;
                let Ok(Ok(())) = write_res else {
                    break;
                };
                if !running.load(Ordering::SeqCst) {
                    break;
                }
                let mut lock = feeder_stdin.lock().await;
                if lock.is_none() {
                    *lock = Some(stdin);
                } else {
                    break;
                }
            }
        });

        *self.playback.lock().await = Some(ActivePlayback {
            child,
            stdin: stdin_slot,
            feeder_task,
            decoder: decoder_slot,
            jitter_buffer,
        });

        {
            let mut inner = self.inner.lock().await;
            inner.active_direction = BridgeDirection::PhoneToPc;
            inner.status = "streaming".to_string();
            inner.error = None;
        }
        info!("Started Phone -> PC audio bridge playback");
        self.publish_state().await;
        Ok(())
    }

    pub async fn handle_incoming_frame(&self, bytes: &[u8]) {
        if !self.playback_running.load(Ordering::SeqCst) {
            return;
        }
        let Some((FRAME_PHONE_TO_PC, _seq, opus_data)) = parse_bridge_frame(bytes) else {
            return;
        };

        let (decoder_slot, jb) = {
            let guard = self.playback.lock().await;
            let Some(pb) = guard.as_ref() else {
                return;
            };
            (Arc::clone(&pb.decoder), Arc::clone(&pb.jitter_buffer))
        };

        let mut pcm_out = vec![0i16; FRAME_SAMPLES_PER_CH * CHANNELS];
        let decoded = {
            let mut dec_lock = decoder_slot.lock().await;
            dec_lock
                .as_mut()
                .and_then(|d| d.decode(opus_data, &mut pcm_out, false).ok())
        };

        let Some(samples_per_ch) = decoded else {
            let errs = self.decode_errors.fetch_add(1, Ordering::SeqCst) + 1;
            if errs == 1 || errs % 100 == 0 {
                warn!(errors = errs, bytes = opus_data.len(), "Dropping corrupt Phone->PC Opus frame; inserting silence");
            }
            jb.push(&SILENCE_STEREO_FRAME);
            return;
        };

        let total_samples = samples_per_ch * CHANNELS;
        let mut pcm_bytes = Vec::with_capacity(total_samples * 2);
        for &s in &pcm_out[..total_samples] {
            pcm_bytes.extend_from_slice(&s.to_le_bytes());
        }
        jb.push(&pcm_bytes);
    }

    async fn stop_internal(&self, error: Option<String>) -> Result<(), String> {
        let _guard = self.lifecycle_lock.lock().await;
        self.stop_capture_locked().await;
        self.stop_playback_locked().await;
        {
            let mut inner = self.inner.lock().await;
            inner.active_direction = BridgeDirection::Off;
            inner.status = if error.is_some() { "error" } else { "idle" }.to_string();
            inner.error = error;
        }
        self.publish_state().await;
        Ok(())
    }

    async fn stop_capture_locked(&self) {
        self.capture_running.store(false, Ordering::SeqCst);
        let Some(mut cap) = self.capture.lock().await.take() else {
            return;
        };
        let _ = cap.child.kill().await;
        let _ = cap.child.wait().await;
        cap.task.abort();
        if let Some(mod_id) = cap.null_sink_module_id {
            let pw_mon = self.pw_monitor.lock().await.clone();
            restore_sink_and_unload(pw_mon.as_ref(), cap.saved_default_sink.as_deref(), &mod_id).await;
        }
        info!("Stopped PC -> Phone audio bridge capture");
    }

    async fn stop_playback_locked(&self) {
        self.playback_running.store(false, Ordering::SeqCst);
        let Some(mut pb) = self.playback.lock().await.take() else {
            return;
        };
        pb.feeder_task.abort();
        *pb.stdin.lock().await = None;
        pb.jitter_buffer.reset();
        let _ = pb.child.kill().await;
        let _ = pb.child.wait().await;
        info!("Stopped Phone -> PC audio bridge playback");
    }

    async fn set_error(&self, err: &str) {
        let mut inner = self.inner.lock().await;
        inner.active_direction = BridgeDirection::Off;
        inner.status = "error".to_string();
        inner.error = Some(err.to_string());
        drop(inner);
        self.publish_state().await;
    }
}

async fn load_virtual_speaker_sink() -> Result<String, String> {
    let out = Command::new("pactl")
        .args([
            "load-module",
            "module-null-sink",
            &format!("sink_name={VIRTUAL_SINK_NAME}"),
            &format!("sink_properties=device.description={VIRTUAL_SINK_DESC}"),
            "rate=48000",
            "channels=2",
            "channel_map=front-left,front-right",
        ])
        .output()
        .await
        .map_err(|e| format!("Failed to load {VIRTUAL_SINK_NAME} null-sink: {e}"))?;

    let mod_id = String::from_utf8_lossy(&out.stdout).trim().to_string();
    if !out.status.success() || mod_id.is_empty() || !mod_id.chars().all(|c| c.is_ascii_digit()) {
        let stderr = String::from_utf8_lossy(&out.stderr);
        return Err(format!("Failed to create virtual sink {VIRTUAL_SINK_NAME}: {stderr}"));
    }
    Ok(mod_id)
}

async fn unload_module(mod_id: &str) -> Result<(), String> {
    if !mod_id.chars().all(|c| c.is_ascii_digit()) || mod_id.is_empty() {
        return Err("Invalid module id".to_string());
    }
    let status = Command::new("pactl")
        .args(["unload-module", mod_id])
        .status()
        .await
        .map_err(|e| format!("Failed to unload module {mod_id}: {e}"))?;
    if status.success() {
        Ok(())
    } else {
        Err(format!("pactl unload-module {mod_id} exited non-zero"))
    }
}

async fn restore_sink_and_unload(
    pw_mon: Option<&Arc<PipeWireMonitor>>,
    saved_sink: Option<&str>,
    mod_id: &str,
) {
    if let Some(sink) = saved_sink {
        if sink != VIRTUAL_SINK_NAME {
            let res = match pw_mon {
                Some(m) => m.set_default_sink(sink).await,
                None => crate::actions::audio_router::switch_to_sink(sink).await,
            };
            if let Err(e) = res {
                warn!(sink, error = %e, "Failed to restore previous default sink after bridge stop");
            }
        }
    }
    if let Err(e) = unload_module(mod_id).await {
        warn!(mod_id, error = %e, "Failed to unload temporary virtual speaker sink");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_decide_auto_direction_truth_table() {
        assert_eq!(decide_auto_direction(false, false, true, true), AutoDecision::Off);
        assert_eq!(decide_auto_direction(false, true, false, true), AutoDecision::Off);
        assert_eq!(decide_auto_direction(true, false, false, true), AutoDecision::Off);
        assert_eq!(decide_auto_direction(true, true, true, true), AutoDecision::Off);
        assert_eq!(decide_auto_direction(true, false, true, false), AutoDecision::PcToPhone);
        assert_eq!(decide_auto_direction(true, true, false, false), AutoDecision::AwaitingProjection);
        assert_eq!(decide_auto_direction(true, true, false, true), AutoDecision::PhoneToPc);
    }

    #[test]
    fn test_pack_and_parse_bridge_frame() {
        let payload = [0xAA, 0xBB, 0xCC];
        let packed = pack_bridge_frame(FRAME_PC_TO_PHONE, 42, &payload);
        assert_eq!(parse_bridge_frame(&packed), Some((FRAME_PC_TO_PHONE, 42, payload.as_slice())));

        let packed_up = pack_bridge_frame(FRAME_PHONE_TO_PC, 255, &payload);
        assert_eq!(parse_bridge_frame(&packed_up), Some((FRAME_PHONE_TO_PC, 255, payload.as_slice())));

        // Phone mic frames (0x00, 0x01) must never be parsed as bridge frames
        assert_eq!(parse_bridge_frame(&[0x00, 1, 2, 3]), None);
        assert_eq!(parse_bridge_frame(&[0x01, 1, 2, 3]), None);
        // Truncated header-only frame rejected
        assert_eq!(parse_bridge_frame(&[FRAME_PHONE_TO_PC, 0]), None);
    }

    #[test]
    fn test_opus_stereo_roundtrip() {
        let mut enc = opus::Encoder::new(SAMPLE_RATE, opus::Channels::Stereo, opus::Application::Audio).unwrap();
        let mut dec = opus::Decoder::new(SAMPLE_RATE, opus::Channels::Stereo).unwrap();
        let input = vec![1200i16; FRAME_SAMPLES_PER_CH * CHANNELS];
        let mut encoded = vec![0u8; 1500];
        let n = enc.encode(&input, &mut encoded).unwrap();
        assert!(n > 0);
        let mut decoded = vec![0i16; FRAME_SAMPLES_PER_CH * CHANNELS];
        let samples = dec.decode(&encoded[..n], &mut decoded, false).unwrap();
        assert_eq!(samples, FRAME_SAMPLES_PER_CH);
    }

    #[test]
    fn test_clamp_bitrate() {
        assert_eq!(clamp_bitrate_kbps(8), MIN_BITRATE_KBPS);
        assert_eq!(clamp_bitrate_kbps(96), 96);
        assert_eq!(clamp_bitrate_kbps(999), MAX_BITRATE_KBPS);
    }

    #[tokio::test]
    async fn test_corrupt_phone_to_pc_frame_inserts_silence() {
        let svc = AudioBridgeService::new();
        let dec = opus::Decoder::new(SAMPLE_RATE, opus::Channels::Stereo).unwrap();
        let jb = Arc::new(JitterBuffer::new(STEREO_PCM_FRAME_BYTES, 1, 4));
        let dummy_child = Command::new("sleep").arg("10").stdin(Stdio::piped()).kill_on_drop(true).spawn().unwrap();
        let feeder_task = tokio::spawn(async {});
        svc.playback_running.store(true, Ordering::SeqCst);
        *svc.playback.lock().await = Some(ActivePlayback {
            child: dummy_child,
            stdin: Arc::new(Mutex::new(None)),
            feeder_task,
            decoder: Arc::new(Mutex::new(Some(dec))),
            jitter_buffer: Arc::clone(&jb),
        });

        let bad = pack_bridge_frame(FRAME_PHONE_TO_PC, 1, &[0xFF, 0xFF]);
        svc.handle_incoming_frame(&bad).await;
        assert_eq!(jb.len(), 1);
        let frame = jb.pop_frame();
        assert_eq!(frame.len(), STEREO_PCM_FRAME_BYTES);
        assert!(frame.iter().all(|&b| b == 0));

        svc.stop_playback_locked().await;
    }
}

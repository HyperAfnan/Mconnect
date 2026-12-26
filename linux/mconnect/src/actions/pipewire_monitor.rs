use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use pipewire as pw;
use pw::device::Device;
use pw::metadata::Metadata;
use pw::node::{Node, NodeState};
use pw::spa::param::ParamType;
use pw::spa::pod::deserialize::PodDeserializer;
use pw::spa::pod::{Pod, Value};
use pw::types::ObjectType;
use tokio::sync::{oneshot, watch};
use tracing::{debug, info, warn};

use super::audio_router::{AudioDeviceType, DetectedTargetDevice};

// Verified against /usr/include/spa-0.2/spa/param/route.h and spa/utils/defs.h:
// SPA_PARAM_ROUTE_direction = 2, SPA_PARAM_ROUTE_name = 4, SPA_PARAM_ROUTE_available = 7
// (index 6 is SPA_PARAM_ROUTE_priority, an Int).
const SPA_PARAM_ROUTE_DIRECTION: u32 = 2;
const SPA_PARAM_ROUTE_NAME: u32 = 4;
const SPA_PARAM_ROUTE_AVAILABLE: u32 = 7;
const SPA_DIRECTION_OUTPUT: u32 = 1;
const SPA_PARAM_AVAILABILITY_YES: u32 = 2;

const SET_DEFAULT_SINK_TIMEOUT: Duration = Duration::from_secs(2);

const RECONNECT_MIN: Duration = Duration::from_secs(2);
const RECONNECT_MAX: Duration = Duration::from_secs(30);

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SinkEntry {
    pub id: u32,
    pub name: String,
    pub description: String,
    pub device_id: Option<u32>,
    pub is_bluetooth: bool,
    pub is_usb: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct DeviceRoutes {
    pub available_headphone_ports: HashSet<String>,
    pub active_output_port: Option<String>,
}

/// Immutable snapshot of the live PipeWire audio graph published over `tokio::sync::watch`.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct AudioGraphSnapshot {
    pub connected: bool,
    pub default_sink: Option<String>,
    pub sinks: Vec<SinkEntry>,
    pub devices: HashMap<u32, DeviceRoutes>,
    pub discord_in_vc: bool,
}

impl AudioGraphSnapshot {
    /// Converts the live PipeWire graph snapshot into prioritized target audio devices
    /// (Bluetooth, USB, and 3.5mm wired headphones with jack-sense availability).
    pub fn target_devices(&self) -> Vec<DetectedTargetDevice> {
        let mut out = Vec::new();
        for sink in &self.sinks {
            let is_default = self.default_sink.as_deref() == Some(sink.name.as_str());
            if sink.is_bluetooth || sink.name.starts_with("bluez_output.") {
                out.push(DetectedTargetDevice {
                    name: sink.name.clone(),
                    description: sink.description.clone(),
                    device_type: AudioDeviceType::Bluetooth,
                    port: None,
                    is_active: is_default,
                });
            } else if sink.is_usb || sink.name.starts_with("alsa_output.usb-") {
                out.push(DetectedTargetDevice {
                    name: sink.name.clone(),
                    description: sink.description.clone(),
                    device_type: AudioDeviceType::Usb,
                    port: None,
                    is_active: is_default,
                });
            } else if let Some(dev_id) = sink.device_id {
                if let Some(routes) = self.devices.get(&dev_id) {
                    if let Some(hp) = routes.available_headphone_ports.iter().min() {
                        let is_active =
                            is_default && routes.active_output_port.as_deref() == Some(hp.as_str());
                        let label = if sink.description.is_empty()
                            || sink.description == "Built-in Audio"
                        {
                            "Wired Headphones (3.5mm Jack)".to_string()
                        } else {
                            format!("{} (3.5mm Jack)", sink.description)
                        };
                        out.push(DetectedTargetDevice {
                            name: sink.name.clone(),
                            description: label,
                            device_type: AudioDeviceType::Wired,
                            port: Some(hp.clone()),
                            is_active,
                        });
                    }
                }
            }
        }
        out
    }
}

pub enum PipeWireCommand {
    SetDefaultSink {
        sink_name: String,
        reply: oneshot::Sender<Result<(), String>>,
    },
    Shutdown,
}

/// Handle to the dedicated native `pipewire-rs` event-loop thread.
/// Eliminates continuous `pactl` subprocess polling for audio routing and Discord VC state.
pub struct PipeWireMonitor {
    snapshot_tx: watch::Sender<AudioGraphSnapshot>,
    cmd_tx: Mutex<Option<pw::channel::Sender<PipeWireCommand>>>,
    shutdown: Arc<AtomicBool>,
    thread: Mutex<Option<std::thread::JoinHandle<()>>>,
}

impl PipeWireMonitor {
    pub fn start() -> Arc<Self> {
        let (snapshot_tx, _) = watch::channel(AudioGraphSnapshot::default());
        let shutdown = Arc::new(AtomicBool::new(false));
        let monitor = Arc::new(Self {
            snapshot_tx,
            cmd_tx: Mutex::new(None),
            shutdown: Arc::clone(&shutdown),
            thread: Mutex::new(None),
        });

        let thread_monitor = Arc::clone(&monitor);
        let handle = std::thread::Builder::new()
            .name("mconnect-pw".to_string())
            .spawn(move || {
                run_supervisor_thread(thread_monitor);
            });

        match handle {
            Ok(h) => {
                *monitor.thread.lock().unwrap() = Some(h);
                info!("Started native pipewire-rs event monitor thread");
            }
            Err(e) => {
                warn!(error = %e, "Failed to spawn pipewire-rs monitor thread");
            }
        }

        monitor
    }

    pub fn subscribe(&self) -> watch::Receiver<AudioGraphSnapshot> {
        self.snapshot_tx.subscribe()
    }

    pub fn snapshot(&self) -> AudioGraphSnapshot {
        self.snapshot_tx.borrow().clone()
    }

    #[allow(dead_code)]
    pub fn is_connected(&self) -> bool {
        self.snapshot_tx.borrow().connected
    }

    pub fn discord_in_vc(&self) -> Option<bool> {
        let snap = self.snapshot_tx.borrow();
        if snap.connected {
            Some(snap.discord_in_vc)
        } else {
            None
        }
    }

    pub async fn set_default_sink(&self, sink_name: &str) -> Result<(), String> {
        let (reply_tx, reply_rx) = oneshot::channel();
        {
            let guard = self.cmd_tx.lock().unwrap();
            let Some(tx) = guard.as_ref() else {
                return Err("PipeWire monitor not connected".to_string());
            };
            tx.send(PipeWireCommand::SetDefaultSink {
                sink_name: sink_name.to_string(),
                reply: reply_tx,
            })
            .map_err(|_| "PipeWire command channel closed".to_string())?;
        }
        match tokio::time::timeout(SET_DEFAULT_SINK_TIMEOUT, reply_rx).await {
            Ok(Ok(res)) => res,
            Ok(Err(_)) => Err("PipeWire monitor dropped SetDefaultSink reply".to_string()),
            Err(_) => Err("Timed out waiting for PipeWire SetDefaultSink".to_string()),
        }
    }

    pub fn shutdown(&self) {
        self.shutdown.store(true, Ordering::SeqCst);
        if let Some(tx) = self.cmd_tx.lock().unwrap().take() {
            let _ = tx.send(PipeWireCommand::Shutdown);
        }
        if let Some(handle) = self.thread.lock().unwrap().take() {
            let _ = handle.join();
        }
    }
}

impl Drop for PipeWireMonitor {
    fn drop(&mut self) {
        self.shutdown.store(true, Ordering::SeqCst);
        if let Some(tx) = self.cmd_tx.lock().unwrap().take() {
            let _ = tx.send(PipeWireCommand::Shutdown);
        }
    }
}

#[derive(Default)]
struct GraphBuilder {
    initial_ready: bool,
    default_sink: Option<String>,
    sinks: HashMap<u32, SinkEntry>,
    devices: HashMap<u32, DeviceRoutes>,
    discord_streams: HashMap<u32, bool>,
}

impl GraphBuilder {
    fn to_snapshot(&self) -> AudioGraphSnapshot {
        let mut sinks: Vec<SinkEntry> = self.sinks.values().cloned().collect();
        sinks.sort_by_key(|s| s.id);
        let discord_in_vc = self.discord_streams.values().any(|&running| running);
        AudioGraphSnapshot {
            connected: true,
            default_sink: self.default_sink.clone(),
            sinks,
            devices: self.devices.clone(),
            discord_in_vc,
        }
    }
}

fn publish_snapshot(tx: &watch::Sender<AudioGraphSnapshot>, builder: &GraphBuilder) {
    if !builder.initial_ready {
        return;
    }
    let next = builder.to_snapshot();
    tx.send_if_modified(|cur| {
        if *cur != next {
            *cur = next;
            true
        } else {
            false
        }
    });
}

fn parse_default_sink_json(raw: &str) -> Option<String> {
    let val: serde_json::Value = serde_json::from_str(raw).ok()?;
    val.get("name")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string())
}

fn parse_route_pod(pod: &Pod) -> Option<(String, bool)> {
    let (_, value) = PodDeserializer::deserialize_any_from(pod.as_bytes()).ok()?;
    let Value::Object(obj) = value else {
        return None;
    };

    let mut is_output = false;
    let mut name: Option<String> = None;
    let mut available = false;

    for prop in obj.properties {
        match prop.key {
            SPA_PARAM_ROUTE_DIRECTION => {
                if let Value::Id(id) = prop.value {
                    is_output = id.0 == SPA_DIRECTION_OUTPUT;
                }
            }
            SPA_PARAM_ROUTE_NAME => {
                if let Value::String(s) = prop.value {
                    name = Some(s);
                }
            }
            SPA_PARAM_ROUTE_AVAILABLE => {
                if let Value::Id(id) = prop.value {
                    available = id.0 == SPA_PARAM_AVAILABILITY_YES;
                }
            }
            _ => {}
        }
    }

    if !is_output {
        return None;
    }
    name.map(|n| (n, available))
}

fn is_headphone_port(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    lower.contains("headphone")
}

fn run_supervisor_thread(monitor: Arc<PipeWireMonitor>) {
    pw::init();
    let mut backoff = RECONNECT_MIN;

    while !monitor.shutdown.load(Ordering::SeqCst) {
        match run_pipewire_session(&monitor) {
            Ok(()) => {
                backoff = RECONNECT_MIN;
            }
            Err(e) => {
                debug!(error = %e, backoff_secs = backoff.as_secs(), "PipeWire monitor disconnected; retrying");
            }
        }

        monitor.snapshot_tx.send_if_modified(|cur| {
            if cur.connected {
                *cur = AudioGraphSnapshot::default();
                true
            } else {
                false
            }
        });
        *monitor.cmd_tx.lock().unwrap() = None;

        if monitor.shutdown.load(Ordering::SeqCst) {
            break;
        }

        let sleep_until = std::time::Instant::now() + backoff;
        while std::time::Instant::now() < sleep_until {
            if monitor.shutdown.load(Ordering::SeqCst) {
                return;
            }
            std::thread::sleep(Duration::from_millis(100));
        }
        backoff = backoff.saturating_mul(2).min(RECONNECT_MAX);
    }
}

fn run_pipewire_session(monitor: &Arc<PipeWireMonitor>) -> Result<(), String> {
    let mainloop = pw::main_loop::MainLoopRc::new(None)
        .map_err(|e| format!("MainLoop init failed: {e}"))?;
    let context = pw::context::ContextRc::new(&mainloop, None)
        .map_err(|e| format!("Context init failed: {e}"))?;
    let core = context
        .connect_rc(None)
        .map_err(|e| format!("PipeWire connect failed: {e}"))?;
    let registry = core
        .get_registry_rc()
        .map_err(|e| format!("Registry fetch failed: {e}"))?;

    let default_metadata: Rc<RefCell<Option<Metadata>>> = Rc::new(RefCell::new(None));
    let _default_meta_listener: Rc<RefCell<Option<pw::metadata::MetadataListener>>> =
        Rc::new(RefCell::new(None));
    let node_proxies: Rc<RefCell<HashMap<u32, (Node, pw::node::NodeListener)>>> =
        Rc::new(RefCell::new(HashMap::new()));
    let device_proxies: Rc<RefCell<HashMap<u32, (Device, pw::device::DeviceListener)>>> =
        Rc::new(RefCell::new(HashMap::new()));
    let graph: Rc<RefCell<GraphBuilder>> = Rc::new(RefCell::new(GraphBuilder::default()));

    // Attach command channel (SetDefaultSink / Shutdown)
    let mainloop_weak = mainloop.downgrade();
    let (cmd_tx, cmd_rx) = pw::channel::channel::<PipeWireCommand>();
    *monitor.cmd_tx.lock().unwrap() = Some(cmd_tx);
    let cmd_meta = Rc::clone(&default_metadata);
    let _cmd_attached = cmd_rx.attach(mainloop.loop_(), move |cmd| match cmd {
        PipeWireCommand::SetDefaultSink { sink_name, reply } => {
            if let Some(meta) = cmd_meta.borrow().as_ref() {
                let json = serde_json::json!({ "name": sink_name }).to_string();
                // Update WirePlumber's persistent configured sink AND the active runtime sink
                // so policy re-evaluations, reconnects, and restarts don't revert to a stale device.
                meta.set_property(
                    0,
                    "default.configured.audio.sink",
                    Some("Spa:String:JSON"),
                    Some(&json),
                );
                meta.set_property(0, "default.audio.sink", Some("Spa:String:JSON"), Some(&json));
                info!(sink = %sink_name, "Set default audio sink via native PipeWire metadata");
                let _ = reply.send(Ok(()));
            } else {
                warn!(sink = %sink_name, "Cannot set default sink: PipeWire default metadata not bound");
                let _ = reply.send(Err("PipeWire default metadata not bound".to_string()));
            }
        }
        PipeWireCommand::Shutdown => {
            if let Some(ml) = mainloop_weak.upgrade() {
                ml.quit();
            }
        }
    });

    // Perform a two-stage initial sync so globals (metadata, sinks, devices) and their
    // initial property/param callbacks (default.audio.sink, EnumRoute, Route) settle
    // before publishing the first snapshot to audio_router.
    let sync_state: Rc<RefCell<(u8, Option<i32>)>> = Rc::new(RefCell::new((0, None)));
    let sync_core = core.clone();
    let sync_graph = Rc::clone(&graph);
    let sync_tx = monitor.snapshot_tx.clone();
    let sync_tracker = Rc::clone(&sync_state);
    let err_ml = mainloop.downgrade();
    let _core_listener = core
        .add_listener_local()
        .done(move |_id, seq| {
            let mut st = sync_tracker.borrow_mut();
            if st.1 != Some(seq.raw()) {
                return;
            }
            if st.0 == 1 {
                st.0 = 2;
                st.1 = sync_core.sync(0).ok().map(|s| s.raw());
                if st.1.is_none() {
                    let mut gb = sync_graph.borrow_mut();
                    gb.initial_ready = true;
                    publish_snapshot(&sync_tx, &gb);
                }
            } else if st.0 == 2 {
                st.0 = 3;
                st.1 = None;
                let mut gb = sync_graph.borrow_mut();
                gb.initial_ready = true;
                publish_snapshot(&sync_tx, &gb);
            }
        })
        .error(move |_id, _seq, res, msg| {
            debug!(res, message = msg, "PipeWire core error");
            if let Some(ml) = err_ml.upgrade() {
                ml.quit();
            }
        })
        .register();

    match core.sync(0) {
        Ok(seq) => {
            *sync_state.borrow_mut() = (1, Some(seq.raw()));
        }
        Err(_) => {
            graph.borrow_mut().initial_ready = true;
            publish_snapshot(&monitor.snapshot_tx, &graph.borrow());
        }
    }

    let reg_bind = registry.clone();
    let graph_add = Rc::clone(&graph);
    let tx_add = monitor.snapshot_tx.clone();
    let meta_slot = Rc::clone(&default_metadata);
    let meta_listener_slot = Rc::clone(&_default_meta_listener);
    let nodes_add = Rc::clone(&node_proxies);
    let devices_add = Rc::clone(&device_proxies);

    let graph_rem = Rc::clone(&graph);
    let tx_rem = monitor.snapshot_tx.clone();
    let nodes_rem = Rc::clone(&node_proxies);
    let devices_rem = Rc::clone(&device_proxies);

    let _reg_listener = registry
        .add_listener_local()
        .global(move |global| {
            let Some(props) = global.props else {
                return;
            };
            let id = global.id;

            match global.type_ {
                ObjectType::Metadata => {
                    if props.get("metadata.name") != Some("default") {
                        return;
                    }
                    let Ok(meta) = reg_bind.bind::<Metadata, _>(global) else {
                        return;
                    };
                    let g = Rc::clone(&graph_add);
                    let tx = tx_add.clone();
                    let listener = meta
                        .add_listener_local()
                        .property(move |subject, key, _type, value| {
                            if subject == 0 && key == Some("default.audio.sink") {
                                let next = value.and_then(parse_default_sink_json);
                                let mut gb = g.borrow_mut();
                                if gb.default_sink != next {
                                    gb.default_sink = next;
                                    publish_snapshot(&tx, &gb);
                                }
                            }
                            0
                        })
                        .register();
                    *meta_slot.borrow_mut() = Some(meta);
                    *meta_listener_slot.borrow_mut() = Some(listener);
                }
                ObjectType::Node => {
                    let media_class = props.get("media.class").unwrap_or("");
                    if media_class == "Audio/Sink" {
                        let name = props.get("node.name").unwrap_or("").to_string();
                        if name.is_empty() {
                            return;
                        }
                        let description = props
                            .get("node.description")
                            .or_else(|| props.get("node.nick"))
                            .unwrap_or(&name)
                            .to_string();
                        let device_id = props
                            .get("device.id")
                            .and_then(|s| s.parse::<u32>().ok());
                        let bus = props.get("device.bus").unwrap_or("");
                        let api = props.get("device.api").unwrap_or("");
                        let is_bluetooth = bus == "bluetooth"
                            || api == "bluez5"
                            || props.get("api.bluez5.connection") == Some("connected")
                            || name.starts_with("bluez_output.");
                        let is_usb = bus == "usb" || name.starts_with("alsa_output.usb-");

                        let mut gb = graph_add.borrow_mut();
                        gb.sinks.insert(
                            id,
                            SinkEntry {
                                id,
                                name,
                                description,
                                device_id,
                                is_bluetooth,
                                is_usb,
                            },
                        );
                        publish_snapshot(&tx_add, &gb);
                    } else if media_class == "Stream/Input/Audio" {
                        let is_discord_rec = props.get("application.process.binary")
                            == Some("Discord")
                            && props.get("media.name") == Some("recStream");
                        if !is_discord_rec {
                            return;
                        }
                        let Ok(node) = reg_bind.bind::<Node, _>(global) else {
                            return;
                        };
                        let g = Rc::clone(&graph_add);
                        let tx = tx_add.clone();
                        let listener = node
                            .add_listener_local()
                            .info(move |info| {
                                let running = matches!(info.state(), NodeState::Running);
                                let mut gb = g.borrow_mut();
                                if gb.discord_streams.get(&id).copied() != Some(running) {
                                    gb.discord_streams.insert(id, running);
                                    publish_snapshot(&tx, &gb);
                                }
                            })
                            .register();
                        nodes_add.borrow_mut().insert(id, (node, listener));
                    }
                }
                ObjectType::Device => {
                    if props.get("media.class") != Some("Audio/Device") {
                        return;
                    }
                    let Ok(device) = reg_bind.bind::<Device, _>(global) else {
                        return;
                    };
                    let g = Rc::clone(&graph_add);
                    let tx = tx_add.clone();
                    let listener = device
                        .add_listener_local()
                        .param(move |_seq, param_id, _index, _next, param| {
                            let Some(pod) = param else {
                                return;
                            };
                            let Some((port_name, available)) = parse_route_pod(pod) else {
                                return;
                            };
                            let mut gb = g.borrow_mut();
                            let entry = gb.devices.entry(id).or_default();
                            let mut changed = false;
                            match param_id {
                                ParamType::EnumRoute => {
                                    if is_headphone_port(&port_name) {
                                        if available {
                                            changed = entry
                                                .available_headphone_ports
                                                .insert(port_name);
                                        } else {
                                            changed = entry
                                                .available_headphone_ports
                                                .remove(&port_name);
                                        }
                                    }
                                }
                                ParamType::Route => {
                                    if entry.active_output_port.as_deref()
                                        != Some(port_name.as_str())
                                    {
                                        entry.active_output_port = Some(port_name);
                                        changed = true;
                                    }
                                }
                                _ => {}
                            }
                            if changed {
                                publish_snapshot(&tx, &gb);
                            }
                        })
                        .register();
                    device.subscribe_params(&[ParamType::EnumRoute, ParamType::Route]);
                    device.enum_params(0, Some(ParamType::EnumRoute), 0, u32::MAX);
                    device.enum_params(0, Some(ParamType::Route), 0, u32::MAX);
                    devices_add.borrow_mut().insert(id, (device, listener));
                }
                _ => {}
            }
        })
        .global_remove(move |id| {
            nodes_rem.borrow_mut().remove(&id);
            devices_rem.borrow_mut().remove(&id);
            let mut gb = graph_rem.borrow_mut();
            let removed_sink = gb.sinks.remove(&id).is_some();
            let removed_dev = gb.devices.remove(&id).is_some();
            let removed_discord = gb.discord_streams.remove(&id).is_some();
            if removed_sink || removed_dev || removed_discord {
                publish_snapshot(&tx_rem, &gb);
            }
        })
        .register();

    mainloop.run();
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_parse_default_sink_json() {
        assert_eq!(
            parse_default_sink_json(r#"{"name":"bluez_output.AA_BB.1"}"#),
            Some("bluez_output.AA_BB.1".to_string())
        );
        assert_eq!(parse_default_sink_json("not json"), None);
    }

    #[test]
    fn test_audio_graph_snapshot_target_devices_and_priority() {
        let mut devices = HashMap::new();
        devices.insert(
            10,
            DeviceRoutes {
                available_headphone_ports: HashSet::from(["analog-output-headphones".to_string()]),
                active_output_port: Some("analog-output-headphones".to_string()),
            },
        );
        let snap = AudioGraphSnapshot {
            connected: true,
            default_sink: Some("alsa_output.pci-0000_00_1f.3.analog-stereo".to_string()),
            sinks: vec![
                SinkEntry {
                    id: 1,
                    name: "alsa_output.pci-0000_00_1f.3.analog-stereo".to_string(),
                    description: "Built-in Audio".to_string(),
                    device_id: Some(10),
                    is_bluetooth: false,
                    is_usb: false,
                },
                SinkEntry {
                    id: 2,
                    name: "bluez_output.11_22_33_44_55_66.1".to_string(),
                    description: "Headset".to_string(),
                    device_id: None,
                    is_bluetooth: true,
                    is_usb: false,
                },
            ],
            devices,
            discord_in_vc: true,
        };

        let targets = snap.target_devices();
        assert_eq!(targets.len(), 2);
        let wired = targets
            .iter()
            .find(|t| t.device_type == AudioDeviceType::Wired)
            .unwrap();
        assert!(wired.is_active);
        assert_eq!(wired.port.as_deref(), Some("analog-output-headphones"));
        assert!(snap.discord_in_vc);
    }

    #[test]
    fn test_parse_route_pod_uses_key_7_for_available_not_priority() {
        use pw::spa::pod::serialize::PodSerializer;
        use pw::spa::pod::{Object, Property, Value};
        use pw::spa::utils::{Id, SpaTypes};

        let build_pod = |availability: u32| -> Vec<u8> {
            let obj = Value::Object(Object {
                type_: SpaTypes::ObjectParamRoute.as_raw(),
                id: ParamType::EnumRoute.as_raw(),
                properties: vec![
                    Property {
                        key: SPA_PARAM_ROUTE_DIRECTION,
                        flags: pw::spa::pod::PropertyFlags::empty(),
                        value: Value::Id(Id(SPA_DIRECTION_OUTPUT)),
                    },
                    Property {
                        key: SPA_PARAM_ROUTE_NAME,
                        flags: pw::spa::pod::PropertyFlags::empty(),
                        value: Value::String("analog-output-headphones".to_string()),
                    },
                    Property {
                        key: 6, // SPA_PARAM_ROUTE_priority (must NOT be misread as availability)
                        flags: pw::spa::pod::PropertyFlags::empty(),
                        value: Value::Int(9900),
                    },
                    Property {
                        key: SPA_PARAM_ROUTE_AVAILABLE, // 7
                        flags: pw::spa::pod::PropertyFlags::empty(),
                        value: Value::Id(Id(availability)),
                    },
                ],
            });
            let mut buf = Vec::new();
            PodSerializer::serialize(std::io::Cursor::new(&mut buf), &obj).unwrap();
            buf
        };

        let avail_bytes = build_pod(SPA_PARAM_AVAILABILITY_YES);
        let avail_pod = Pod::from_bytes(&avail_bytes).unwrap();
        assert_eq!(
            parse_route_pod(avail_pod),
            Some(("analog-output-headphones".to_string(), true))
        );

        let unavail_bytes = build_pod(1); // SPA_PARAM_AVAILABILITY_no
        let unavail_pod = Pod::from_bytes(&unavail_bytes).unwrap();
        assert_eq!(
            parse_route_pod(unavail_pod),
            Some(("analog-output-headphones".to_string(), false))
        );
    }
}

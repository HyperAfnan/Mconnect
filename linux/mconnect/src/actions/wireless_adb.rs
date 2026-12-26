use crate::protocol::WireMessage;
use crate::runtime_state;
use crate::server::is_trusted_peer_ip;
use mdns_sd::{ServiceDaemon, ServiceEvent};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::time::{Duration, Instant};
use tokio::process::Command;
use tokio::sync::{broadcast, Mutex, Notify};
use tracing::{debug, info, warn};

const ADB_TLS_CONNECT_SERVICE: &str = "_adb-tls-connect._tcp.local.";
const ADB_TLS_PAIRING_SERVICE: &str = "_adb-tls-pairing._tcp.local.";
const MDNS_DISCOVER_TIMEOUT: Duration = Duration::from_secs(10);
const MDNS_PAIRING_TIMEOUT: Duration = Duration::from_secs(15);
const ADB_CMD_TIMEOUT: Duration = Duration::from_secs(10);
const REMOTE_ENABLE_WAIT_TIMEOUT: Duration = Duration::from_secs(12);

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct WirelessAdbState {
    pub enabled: bool,
    pub connected: bool,
    pub endpoint: Option<String>,
    pub state: String,
    pub message: Option<String>,
}

impl Default for WirelessAdbState {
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

struct WirelessAdbController {
    state: WirelessAdbState,
    connected_serial: Option<String>,
    event_tx: Option<broadcast::Sender<WireMessage>>,
    state_watch: Option<crate::channels::StateWatchers>,
    report_seq: u64,
    last_report_permission_granted: Option<bool>,
    last_report_enabled: Option<bool>,
    last_report_error: Option<String>,
    active_remote_wait: bool,
}

impl Default for WirelessAdbController {
    fn default() -> Self {
        Self {
            state: WirelessAdbState::default(),
            connected_serial: None,
            event_tx: None,
            state_watch: None,
            report_seq: 0,
            last_report_permission_granted: None,
            last_report_enabled: None,
            last_report_error: None,
            active_remote_wait: false,
        }
    }
}

/// Owns wireless ADB connection state, report sequencing, and notification latch (no globals).
#[derive(Default)]
pub struct WirelessAdbService {
    controller: Mutex<WirelessAdbController>,
    report_notify: Notify,
}

impl WirelessAdbService {
    pub fn new() -> Self {
        Self::default()
    }

    pub async fn init(
        &self,
        event_tx: broadcast::Sender<WireMessage>,
        state_watch: crate::channels::StateWatchers,
    ) {
        let mut ctrl = self.controller.lock().await;
        ctrl.event_tx = Some(event_tx);
        ctrl.state_watch = Some(state_watch);
        info!("Wireless ADB controller initialized (on-demand mDNS, zero idle polling)");
    }

    async fn publish_state(&self, next: WirelessAdbState, runtime: &crate::runtime_state::RuntimeState) {
        let state_watch = {
            let mut ctrl = self.controller.lock().await;
            ctrl.state = next.clone();
            ctrl.state_watch.clone()
        };

        runtime.set_wireless_adb_state(runtime_state::WirelessAdbRuntimeInfo {
            enabled: next.enabled,
            connected: next.connected,
            endpoint: next.endpoint.clone(),
            state: next.state.clone(),
            message: next.message.clone(),
        });

        if let Some(watch) = state_watch {
            watch.publish_wireless_adb(next);
        }
    }

    async fn send_set_enabled_event(&self, enabled: bool) -> Result<(), String> {
        let tx = {
            let ctrl = self.controller.lock().await;
            ctrl.event_tx.clone()
        };
        let Some(tx) = tx else {
            return Err("Daemon event bus not initialized".to_string());
        };
        let msg = WireMessage {
            msg_type: "event".to_string(),
            id: None,
            payload: Some(json!({
                "event_type": "adb_wireless_set_enabled",
                "data": { "enabled": enabled },
            })),
        };
        tx.send(msg)
            .map(|_| ())
            .map_err(|_| "No connected Android client available".to_string())
    }
}

/// Converts IPv4-mapped IPv6 addresses (`::ffff:192.168.1.5`) into plain IPv4.
pub fn normalize_ip(ip: IpAddr) -> IpAddr {
    match ip {
        IpAddr::V6(v6) => v6.to_ipv4_mapped().map(IpAddr::V4).unwrap_or(IpAddr::V6(v6)),
        IpAddr::V4(v4) => IpAddr::V4(v4),
    }
}

/// Ensures the resolved wireless ADB endpoint is on a trusted private/loopback IP with a non-zero port.
pub fn validate_endpoint(ip: IpAddr, port: u16) -> Result<SocketAddr, String> {
    let normalized = normalize_ip(ip);
    if port == 0 {
        return Err("Invalid wireless ADB port (0)".to_string());
    }
    if !is_trusted_peer_ip(&normalized) {
        return Err(format!("Refusing wireless ADB connection to untrusted IP: {normalized}"));
    }
    Ok(SocketAddr::new(normalized, port))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MatchedAdbDevice {
    /// Serial accepted by `adb -s <serial>` / `adb disconnect <serial>` (either `ip:port` or `adb-..._adb-tls-connect._tcp`).
    pub serial: String,
    /// Resolved `ip:port` endpoint string for display and validation.
    pub endpoint: String,
}

/// Strictly validates an Android Wireless Debugging pairing code (exactly 6 ASCII digits).
pub fn validate_pairing_code(code: &str) -> Result<&str, String> {
    let trimmed = code.trim();
    if trimmed.len() == 6 && trimmed.bytes().all(|b| b.is_ascii_digit()) {
        Ok(trimmed)
    } else {
        Err("Pairing code must be exactly 6 digits".to_string())
    }
}

/// Redacts occurrences of a pairing code from command output or error strings.
fn redact_pairing_code(text: &str, code: &str) -> String {
    if code.is_empty() {
        text.to_string()
    } else {
        text.replace(code, "******")
    }
}

/// Parses a single `adb devices` line into `(serial, status)`, preserving spaces in mDNS serials.
fn parse_adb_device_line(line: &str) -> Option<(&str, &str)> {
    let trimmed = line.trim();
    if trimmed.is_empty() || trimmed.starts_with("List of devices") || trimmed.starts_with('*') {
        return None;
    }
    if trimmed.contains('\t') {
        let mut parts = trimmed.split('\t').map(str::trim).filter(|s| !s.is_empty());
        let serial = parts.next()?;
        let status = parts.next()?;
        Some((serial, status))
    } else {
        let mut parts = trimmed.split_whitespace();
        let serial = parts.next()?;
        let status = parts.next()?;
        if parts.next().is_some() {
            return None;
        }
        Some((serial, status))
    }
}

/// Parses a single `adb mdns services` line into `(instance, service_type, addr)`,
/// preserving spaces inside collision-suffixed instance names (e.g., `adb-... (2)`).
fn parse_adb_mdns_line(line: &str) -> Option<(&str, &str, &str)> {
    let trimmed = line.trim();
    if trimmed.is_empty() || trimmed.starts_with("List of discovered") || trimmed.starts_with('*') {
        return None;
    }
    if trimmed.contains('\t') {
        let mut parts = trimmed.split('\t').map(str::trim).filter(|s| !s.is_empty());
        let instance = parts.next()?;
        let service_type = parts.next()?;
        let addr = parts.next()?;
        Some((instance, service_type, addr))
    } else {
        let mut parts = trimmed.split_whitespace();
        let instance = parts.next()?;
        let service_type = parts.next()?;
        let addr = parts.next()?;
        if parts.next().is_some() {
            return None;
        }
        Some((instance, service_type, addr))
    }
}

/// Parses `adb mdns services` output for a specific service type (`_adb-tls-connect._tcp` or `_adb-tls-pairing._tcp`).
fn parse_adb_mdns_services_for_type(output: &str, wanted_type: &str) -> HashMap<String, SocketAddr> {
    let mut map = HashMap::new();
    for line in output.lines() {
        let Some((instance, service_type, addr_str)) = parse_adb_mdns_line(line) else {
            continue;
        };
        if service_type != wanted_type {
            continue;
        }
        if let Ok(addr) = addr_str.parse::<SocketAddr>() {
            let normalized = SocketAddr::new(normalize_ip(addr.ip()), addr.port());
            map.insert(format!("{instance}.{service_type}"), normalized);
        }
    }
    map
}

/// Parses `adb mdns services` output into a map of `<instance>._adb-tls-connect._tcp` -> resolved `SocketAddr`.
/// Ignores pairing services (`_adb-tls-pairing._tcp`) and non-`SocketAddr` lines.
pub fn parse_adb_mdns_services(output: &str) -> HashMap<String, SocketAddr> {
    parse_adb_mdns_services_for_type(output, "_adb-tls-connect._tcp")
}

/// Extracts the first `_adb-tls-pairing._tcp` port for `target_ip` from `adb mdns services` output.
pub fn find_mdns_pairing_port_for_ip(mdns_output: &str, target_ip: IpAddr) -> Option<u16> {
    let target = normalize_ip(target_ip);
    parse_adb_mdns_services_for_type(mdns_output, "_adb-tls-pairing._tcp")
        .into_values()
        .find(|addr| normalize_ip(addr.ip()) == target && addr.port() > 0)
        .map(|addr| addr.port())
}

/// Returns true if `adb devices` output contains at least one active mDNS TLS serial (`device` state).
fn has_mdns_tls_device_serial(devices_output: &str) -> bool {
    devices_output.lines().any(|line| {
        matches!(
            parse_adb_device_line(line),
            Some((serial, "device")) if serial.ends_with("._adb-tls-connect._tcp")
        )
    })
}

/// Extracts all active wireless ADB devices matching `target_ip`, supporting both direct `ip:port`
/// serials and mDNS auto-connected `<instance>._adb-tls-connect._tcp` serials via `adb mdns services`.
pub fn parse_all_adb_devices_with_mdns(
    devices_output: &str,
    mdns_output: &str,
    target_ip: IpAddr,
) -> Vec<MatchedAdbDevice> {
    let target = normalize_ip(target_ip);
    let mdns_map = parse_adb_mdns_services(mdns_output);
    let mut matches = Vec::new();
    for line in devices_output.lines() {
        let Some((serial, status)) = parse_adb_device_line(line) else {
            continue;
        };
        if status != "device" {
            continue;
        }
        if let Ok(addr) = serial.parse::<SocketAddr>() {
            if normalize_ip(addr.ip()) == target {
                matches.push(MatchedAdbDevice {
                    serial: serial.to_string(),
                    endpoint: SocketAddr::new(normalize_ip(addr.ip()), addr.port()).to_string(),
                });
            }
        } else if let Some(addr) = mdns_map.get(serial) {
            if normalize_ip(addr.ip()) == target {
                matches.push(MatchedAdbDevice {
                    serial: serial.to_string(),
                    endpoint: addr.to_string(),
                });
            }
        }
    }
    // Prefer mDNS auto-connected serials (`<instance>._adb-tls-connect._tcp`) over direct `ip:port`
    matches.sort_by_key(|d| {
        if d.serial.ends_with("._adb-tls-connect._tcp") {
            0
        } else {
            1
        }
    });
    matches
}

/// Picks the preferred primary transport (mDNS-first) and returns any redundant direct `ip:port`
/// serials that point to the same device when an mDNS transport is already active.
pub fn select_primary_and_redundant_serials(
    matches: &[MatchedAdbDevice],
) -> Option<(&MatchedAdbDevice, Vec<String>)> {
    let primary = matches
        .iter()
        .find(|d| d.serial.ends_with("._adb-tls-connect._tcp"))
        .or_else(|| matches.first())?;
    let has_mdns = primary.serial.ends_with("._adb-tls-connect._tcp");
    let redundant = if has_mdns {
        matches
            .iter()
            .filter(|d| d.serial != primary.serial && d.serial.parse::<SocketAddr>().is_ok())
            .map(|d| d.serial.clone())
            .collect()
    } else {
        Vec::new()
    };
    Some((primary, redundant))
}

/// Extracts all active wireless `ip:port` endpoints for `target_ip` from `adb devices` output.
#[cfg(test)]
pub fn parse_all_adb_devices_for_ip(output: &str, target_ip: IpAddr) -> Vec<String> {
    parse_all_adb_devices_with_mdns(output, "", target_ip)
        .into_iter()
        .map(|d| d.serial)
        .collect()
}

/// Extracts the first active wireless `ip:port` endpoint for `target_ip` from `adb devices` output.
#[cfg(test)]
pub fn parse_adb_devices_for_ip(output: &str, target_ip: IpAddr) -> Option<String> {
    parse_all_adb_devices_for_ip(output, target_ip).into_iter().next()
}

/// Returns all unique `_adb-tls-connect._tcp` ports for `target_ip`, preferring collision-suffixed
/// instances (e.g., ` (2)`) first since they represent newer re-advertisements after toggles.
pub fn find_mdns_tls_ports_for_ip(mdns_output: &str, target_ip: IpAddr) -> Vec<u16> {
    let target = normalize_ip(target_ip);
    let mut entries: Vec<(String, u16)> = parse_adb_mdns_services(mdns_output)
        .into_iter()
        .filter(|(_, addr)| normalize_ip(addr.ip()) == target && addr.port() > 0)
        .map(|(service, addr)| {
            let instance = service
                .strip_suffix("._adb-tls-connect._tcp")
                .unwrap_or(&service)
                .to_string();
            (instance, addr.port())
        })
        .collect();

    entries.sort_by(|(a_name, a_port), (b_name, b_port)| {
        let a_coll = a_name.ends_with(')');
        let b_coll = b_name.ends_with(')');
        b_coll
            .cmp(&a_coll)
            .then_with(|| b_name.cmp(a_name))
            .then_with(|| b_port.cmp(a_port))
    });

    let mut ports = Vec::new();
    for (_, port) in entries {
        if !ports.contains(&port) {
            ports.push(port);
        }
    }
    ports
}

/// Extracts the first preferred `_adb-tls-connect._tcp` port for `target_ip` from `adb mdns services` output.
#[cfg(test)]
pub fn find_mdns_tls_port_for_ip(mdns_output: &str, target_ip: IpAddr) -> Option<u16> {
    find_mdns_tls_ports_for_ip(mdns_output, target_ip).into_iter().next()
}

fn is_retryable_port_error(state: &str, output: &str) -> bool {
    if state == "pair_required" {
        return false;
    }
    let lower = output.to_lowercase();
    lower.contains("connection refused")
        || lower.contains("failed to connect")
        || lower.contains("cannot connect")
        || lower.contains("unable to connect")
        || lower.contains("timed out")
}

/// Classifies `adb connect` failures into a structured state string and readable message.
pub fn classify_adb_connect_error(output: &str) -> (&'static str, String) {
    let trimmed = output.trim();
    let lower = trimmed.to_lowercase();
    if lower.contains("pairing") || lower.contains("not paired") || lower.contains("failed to authenticate") {
        (
            "pair_required",
            "Device is not paired for Wireless Debugging yet. Pair once from Developer Options.".to_string(),
        )
    } else if lower.contains("connection refused") {
        (
            "error",
            "Wireless Debugging refused connection. Ensure it is enabled on the phone.".to_string(),
        )
    } else if lower.contains("no route to host") || lower.contains("network is unreachable") {
        (
            "error",
            "Phone is unreachable on the local network.".to_string(),
        )
    } else if trimmed.is_empty() {
        ("error", "adb connect failed with no output.".to_string())
    } else {
        ("error", trimmed.to_string())
    }
}

async fn run_adb_command_with_stdin(
    args: &[&str],
    stdin_data: &str,
) -> Result<String, (&'static str, String)> {
    use std::process::Stdio;
    use tokio::io::AsyncWriteExt;

    let mut cmd = Command::new("adb");
    cmd.args(args)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .kill_on_drop(true);

    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            return Err(("error", "adb binary not found on host PATH".to_string()));
        }
        Err(e) => {
            return Err(("error", format!("Failed to invoke adb: {e}")));
        }
    };

    if let Some(mut stdin) = child.stdin.take() {
        let _ = tokio::time::timeout(ADB_CMD_TIMEOUT, async {
            let _ = stdin.write_all(stdin_data.as_bytes()).await;
            let _ = stdin.shutdown().await;
        })
        .await;
    }

    let output = match tokio::time::timeout(ADB_CMD_TIMEOUT, child.wait_with_output()).await {
        Ok(Ok(out)) => out,
        Ok(Err(e)) => return Err(("error", format!("Failed waiting for adb: {e}"))),
        Err(_) => return Err(("error", format!("adb {} timed out", args.join(" ")))),
    };

    let stdout = String::from_utf8_lossy(&output.stdout).to_string();
    let stderr = String::from_utf8_lossy(&output.stderr).to_string();
    let combined = match (stdout.trim().is_empty(), stderr.trim().is_empty()) {
        (false, true) => stdout,
        (true, false) => stderr,
        (false, false) => format!("{stdout}\n{stderr}"),
        (true, true) => String::new(),
    };

    if output.status.success() {
        Ok(combined)
    } else {
        Err(("error", combined))
    }
}

fn build_pair_args(pair_endpoint: &str) -> [&str; 2] {
    ["pair", pair_endpoint]
}

fn try_begin_pair(ctrl: &mut WirelessAdbController) -> Result<WirelessAdbState, String> {
    if ctrl.active_remote_wait {
        return Err("Wireless ADB enable request is already in progress".to_string());
    }
    if ctrl.state.state == "pairing" {
        return Err("Wireless ADB pairing is already in progress".to_string());
    }
    let next = WirelessAdbState {
        enabled: true,
        connected: false,
        endpoint: None,
        state: "pairing".to_string(),
        message: Some("Searching for Wireless Debugging pairing dialog...".to_string()),
    };
    ctrl.state = next.clone();
    Ok(next)
}

async fn run_adb_command(args: &[&str]) -> Result<String, (&'static str, String)> {
    let mut cmd = Command::new("adb");
    cmd.args(args);
    cmd.kill_on_drop(true);

    let output = match tokio::time::timeout(ADB_CMD_TIMEOUT, cmd.output()).await {
        Ok(Ok(out)) => out,
        Ok(Err(e)) if e.kind() == std::io::ErrorKind::NotFound => {
            return Err(("error", "adb binary not found on host PATH".to_string()));
        }
        Ok(Err(e)) => {
            return Err(("error", format!("Failed to invoke adb: {e}")));
        }
        Err(_) => {
            return Err(("error", format!("adb {} timed out", args.join(" "))));
        }
    };

    let stdout = String::from_utf8_lossy(&output.stdout).to_string();
    let stderr = String::from_utf8_lossy(&output.stderr).to_string();
    let combined = match (stdout.trim().is_empty(), stderr.trim().is_empty()) {
        (false, true) => stdout,
        (true, false) => stderr,
        (false, false) => format!("{stdout}\n{stderr}"),
        (true, true) => String::new(),
    };

    if output.status.success() {
        Ok(combined)
    } else {
        Err(("error", combined))
    }
}

async fn discover_mdns_service_ports(
    target_ip: IpAddr,
    mdns_type: &'static str,
    local_service: &'static str,
    timeout: Duration,
    not_found_msg: String,
) -> Result<Vec<u16>, String> {
    let target = normalize_ip(target_ip);
    if let Ok(mdns_out) = run_adb_command(&["mdns", "services"]).await {
        let ports = if mdns_type == "_adb-tls-pairing._tcp" {
            find_mdns_pairing_port_for_ip(&mdns_out, target)
                .into_iter()
                .collect()
        } else {
            find_mdns_tls_ports_for_ip(&mdns_out, target)
        };
        if !ports.is_empty() {
            debug!(ip = %target, ports = ?ports, service = mdns_type, "Resolved wireless ADB port(s) via adb mdns services");
            return Ok(ports);
        }
    }
    tokio::task::spawn_blocking(move || {
        let daemon = ServiceDaemon::new()
            .map_err(|e| format!("Failed to start temporary mDNS browser: {e}"))?;
        let receiver = daemon
            .browse(local_service)
            .map_err(|e| format!("Failed to browse {local_service}: {e}"))?;

        let deadline = Instant::now() + timeout;
        let mut found_port: Option<u16> = None;

        while Instant::now() < deadline {
            let remaining = deadline.saturating_duration_since(Instant::now());
            let wait = remaining.min(Duration::from_millis(250));
            match receiver.recv_timeout(wait) {
                Ok(ServiceEvent::ServiceResolved(info)) => {
                    let ip_matches = info
                        .get_addresses()
                        .iter()
                        .any(|addr| normalize_ip(*addr) == target);
                    if ip_matches && info.get_port() > 0 {
                        debug!(
                            ip = %target,
                            port = info.get_port(),
                            fullname = %info.get_fullname(),
                            service = local_service,
                            "Resolved wireless ADB mDNS service"
                        );
                        found_port = Some(info.get_port());
                        break;
                    }
                }
                Ok(_) => {}
                Err(_) if !receiver.is_disconnected() => continue,
                Err(_) => break,
            }
        }

        let _ = daemon.stop_browse(local_service);
        let _ = daemon.shutdown();

        found_port.map(|p| vec![p]).ok_or(not_found_msg)
    })
    .await
    .map_err(|e| format!("mDNS discovery task failed: {e}"))?
}

async fn discover_adb_tls_ports(target_ip: IpAddr, timeout: Duration) -> Result<Vec<u16>, String> {
    let target = normalize_ip(target_ip);
    discover_mdns_service_ports(
        target,
        "_adb-tls-connect._tcp",
        ADB_TLS_CONNECT_SERVICE,
        timeout,
        format!(
            "Wireless Debugging service not found for {target}. Ensure Wireless Debugging is turned on and both devices are on the same Wi-Fi."
        ),
    )
    .await
}

async fn discover_adb_pairing_port(target_ip: IpAddr, timeout: Duration) -> Result<u16, String> {
    let target = normalize_ip(target_ip);
    let ports = discover_mdns_service_ports(
        target,
        "_adb-tls-pairing._tcp",
        ADB_TLS_PAIRING_SERVICE,
        timeout,
        format!(
            "Pairing dialog not detected for {target}. Open Developer Options → Wireless Debugging → Pair device with pairing code."
        ),
    )
    .await?;
    ports
        .into_iter()
        .next()
        .ok_or_else(|| format!("Pairing dialog not detected for {target}."))
}

/// Pairs the host's ADB key with the authenticated phone via `_adb-tls-pairing._tcp`,
/// then immediately connects to Wireless Debugging.
/// Sends `input keyevent 223` (`KEYCODE_SLEEP`) to the specified connected ADB serial.
pub async fn send_sleep_key(serial: &str) -> Result<(), String> {
    let valid_serial = validate_adb_serial(serial)?;
    run_adb_command(&["-s", valid_serial, "shell", "input", "keyevent", "223"])
        .await
        .map(|_| {
            info!(serial = %valid_serial, "Sent sleep keyevent (223) to device");
        })
        .map_err(|(_, e)| format!("Failed to send sleep keyevent to {valid_serial}: {}", e.trim()))
}

/// Validates an `adb -s <serial>` argument (non-empty, no leading `-`, no whitespace or control chars).
pub fn validate_adb_serial(serial: &str) -> Result<&str, String> {
    let trimmed = serial.trim();
    let allow_spaces = trimmed.ends_with("._adb-tls-connect._tcp");
    if trimmed.is_empty()
        || trimmed.starts_with('-')
        || trimmed.chars().any(|c| {
            c.is_control() || (c.is_whitespace() && !(allow_spaces && c == ' '))
        })
    {
        return Err("Invalid ADB device serial".to_string());
    }
    Ok(trimmed)
}

async fn list_connected_for_peer(peer_ip: IpAddr) -> Result<Vec<MatchedAdbDevice>, String> {
    let devices_out = run_adb_command(&["devices"]).await.map_err(|(_, e)| e)?;
    let mdns_out = if has_mdns_tls_device_serial(&devices_out) {
        run_adb_command(&["mdns", "services"]).await.unwrap_or_default()
    } else {
        String::new()
    };
    Ok(parse_all_adb_devices_with_mdns(&devices_out, &mdns_out, peer_ip))
}

async fn check_already_connected(peer_ip: IpAddr) -> Option<MatchedAdbDevice> {
    list_connected_for_peer(peer_ip).await.ok()?.into_iter().next()
}

impl WirelessAdbService {
pub async fn pair_for_peer(&self, peer_ip: IpAddr, raw_code: &str, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    let normalized = normalize_ip(peer_ip);
    if !is_trusted_peer_ip(&normalized) {
        return Err(format!("Refusing wireless ADB pairing with untrusted IP: {normalized}"));
    }
    let code = validate_pairing_code(raw_code)?.to_string();

    let pair_state = {
        let mut ctrl = self.controller.lock().await;
        try_begin_pair(&mut ctrl)?
    };
    self.publish_state(pair_state, runtime).await;

    let port = match discover_adb_pairing_port(normalized, MDNS_PAIRING_TIMEOUT).await {
        Ok(p) => p,
        Err(err) => {
            self.publish_state(WirelessAdbState {
                enabled: true,
                connected: false,
                endpoint: None,
                state: "pair_required".to_string(),
                message: Some(err.clone()),
            }, runtime)
            .await;
            return Err(err);
        }
    };

    let pair_endpoint = validate_endpoint(normalized, port)?.to_string();
    info!(endpoint = %pair_endpoint, "Attempting wireless ADB pairing (code redacted)");

    let pair_args = build_pair_args(&pair_endpoint);
    let pair_stdin = format!("{code}\n");
    let pair_output = match run_adb_command_with_stdin(&pair_args, &pair_stdin).await {
        Ok(out) => redact_pairing_code(&out, &code),
        Err((_, out)) => {
            let safe_err = redact_pairing_code(&out, &code);
            let msg = if safe_err.trim().is_empty() {
                "Wireless ADB pairing failed".to_string()
            } else {
                safe_err.trim().to_string()
            };
            self.publish_state(WirelessAdbState {
                enabled: true,
                connected: false,
                endpoint: None,
                state: "pair_required".to_string(),
                message: Some(msg.clone()),
            }, runtime)
            .await;
            return Err(msg);
        }
    };

    let lower = pair_output.to_lowercase();
    if lower.contains("failed") || lower.contains("error") || !lower.contains("successfully paired") {
        let msg = if pair_output.trim().is_empty() {
            "Pairing failed. Check the 6-digit code and try again.".to_string()
        } else {
            pair_output.trim().to_string()
        };
        self.publish_state(WirelessAdbState {
            enabled: true,
            connected: false,
            endpoint: None,
            state: "pair_required".to_string(),
            message: Some(msg.clone()),
        }, runtime)
        .await;
        return Err(msg);
    }

    info!(endpoint = %pair_endpoint, "Wireless ADB paired successfully; connecting");
    tokio::time::sleep(Duration::from_millis(350)).await;
    self.connect_for_peer(normalized, runtime).await
}

async fn set_connected_serial(&self, serial: Option<String>) {
    let mut ctrl = self.controller.lock().await;
    ctrl.connected_serial = serial;
}

pub async fn get_state(&self, peer_ip: Option<IpAddr>, runtime: &crate::runtime_state::RuntimeState) -> WirelessAdbState {
    if let Some(ip) = peer_ip {
        if let Some(matched) = check_already_connected(ip).await {
            self.set_connected_serial(Some(matched.serial)).await;
            let state = WirelessAdbState {
                enabled: true,
                connected: true,
                endpoint: Some(matched.endpoint.clone()),
                state: "connected".to_string(),
                message: Some(format!("Connected to {}", matched.endpoint)),
            };
            self.publish_state(state.clone(), runtime).await;
            return state;
        }
    }

    let (current, cached_serial) = {
        let ctrl = self.controller.lock().await;
        (ctrl.state.clone(), ctrl.connected_serial.clone())
    };
    if current.connected {
        let still_connected = if let Some(ref ep) = current.endpoint {
            if let Ok(addr) = ep.parse::<SocketAddr>() {
                check_already_connected(addr.ip()).await.is_some()
            } else {
                false
            }
        } else {
            false
        } || match cached_serial.as_deref() {
            Some(serial) => run_adb_command(&["devices"])
                .await
                .map(|out| {
                    out.lines().any(|line| {
                        matches!(parse_adb_device_line(line), Some((s, "device")) if s == serial)
                    })
                })
                .unwrap_or(false),
            None => false,
        };

        if still_connected {
            return current;
        }

        self.set_connected_serial(None).await;
        let disconnected = WirelessAdbState::default();
        self.publish_state(disconnected.clone(), runtime).await;
        return disconnected;
    }
    current
}

pub async fn connect_for_peer(&self, peer_ip: IpAddr, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    let normalized = normalize_ip(peer_ip);
    if !is_trusted_peer_ip(&normalized) {
        return Err(format!("Refusing wireless ADB connection to untrusted IP: {normalized}"));
    }

    if let Some(matched) = check_already_connected(normalized).await {
        self.set_connected_serial(Some(matched.serial)).await;
        let msg = format!("Already connected to {}", matched.endpoint);
        self.publish_state(WirelessAdbState {
            enabled: true,
            connected: true,
            endpoint: Some(matched.endpoint),
            state: "connected".to_string(),
            message: Some(msg.clone()),
        }, runtime)
        .await;
        return Ok(msg);
    }

    self.publish_state(WirelessAdbState {
        enabled: true,
        connected: false,
        endpoint: None,
        state: "discovering".to_string(),
        message: Some(format!("Searching for Wireless Debugging on {normalized}...")),
    }, runtime)
    .await;

    let candidate_ports = match discover_adb_tls_ports(normalized, MDNS_DISCOVER_TIMEOUT).await {
        Ok(ports) => ports,
        Err(err) => {
            self.publish_state(WirelessAdbState {
                enabled: false,
                connected: false,
                endpoint: None,
                state: "error".to_string(),
                message: Some(err.clone()),
            }, runtime)
            .await;
            return Err(err);
        }
    };

    // Give host adb server a brief moment to finish its own mDNS auto-connect
    // so we reuse that single transport instead of opening a duplicate `ip:port` one.
    tokio::time::sleep(Duration::from_millis(500)).await;
    if let Some(matched) = check_already_connected(normalized).await {
        self.set_connected_serial(Some(matched.serial)).await;
        let msg = format!("Connected to {}", matched.endpoint);
        info!(endpoint = %matched.endpoint, "Reused mDNS auto-connected wireless ADB transport");
        self.publish_state(WirelessAdbState {
            enabled: true,
            connected: true,
            endpoint: Some(matched.endpoint),
            state: "connected".to_string(),
            message: Some(msg.clone()),
        }, runtime)
        .await;
        return Ok(msg);
    }

    let mut last_endpoint: Option<String> = None;
    let mut last_error: Option<(&'static str, String)> = None;
    let mut connected_output: Option<(String, String)> = None;
    let mut ports_to_try = candidate_ports;

    // Allow one retry pass after a brief wait in case adbd is still finishing
    // TLS startup or mDNS still held a stale port right after toggling Wireless Debugging.
    for attempt in 0..2 {
        if attempt > 0 {
            tokio::time::sleep(Duration::from_millis(800)).await;
            if let Some(matched) = check_already_connected(normalized).await {
                self.set_connected_serial(Some(matched.serial)).await;
                let msg = format!("Connected to {}", matched.endpoint);
                info!(endpoint = %matched.endpoint, "Reused mDNS auto-connected wireless ADB transport on retry");
                self.publish_state(WirelessAdbState {
                    enabled: true,
                    connected: true,
                    endpoint: Some(matched.endpoint),
                    state: "connected".to_string(),
                    message: Some(msg.clone()),
                }, runtime)
                .await;
                return Ok(msg);
            }
            if let Ok(refreshed) = discover_adb_tls_ports(normalized, Duration::from_secs(3)).await {
                ports_to_try = refreshed;
            }
        }

        let mut fatal = false;
        for (idx, port) in ports_to_try.iter().copied().enumerate() {
            let endpoint = validate_endpoint(normalized, port)?.to_string();
            last_endpoint = Some(endpoint.clone());

            self.publish_state(WirelessAdbState {
                enabled: true,
                connected: false,
                endpoint: Some(endpoint.clone()),
                state: "connecting".to_string(),
                message: Some(format!("Connecting to {endpoint}...")),
            }, runtime)
            .await;

            let connect_output = match run_adb_command(&["connect", &endpoint]).await {
                Ok(out) => out,
                Err((_, out)) => {
                    let (err_state, err_msg) = classify_adb_connect_error(&out);
                    if is_retryable_port_error(err_state, &out) {
                        info!(endpoint = %endpoint, error = %err_msg, attempt = attempt + 1, "Wireless ADB port failed; trying next mDNS candidate");
                        last_error = Some((err_state, err_msg));
                        let has_more = idx + 1 < ports_to_try.len();
                        if !has_more && attempt == 0 {
                            break;
                        }
                        continue;
                    }
                    last_error = Some((err_state, err_msg));
                    fatal = true;
                    break;
                }
            };

            // `adb connect` exits 0 even on failures like "failed to connect to ..."
            let lower = connect_output.to_lowercase();
            if lower.contains("failed to connect")
                || lower.contains("cannot connect")
                || lower.contains("unable to connect")
                || lower.contains("connection refused")
                || lower.contains("failed to authenticate")
            {
                let (err_state, err_msg) = classify_adb_connect_error(&connect_output);
                if is_retryable_port_error(err_state, &connect_output) {
                    info!(endpoint = %endpoint, error = %err_msg, attempt = attempt + 1, "Wireless ADB port refused connection; trying next mDNS candidate");
                    last_error = Some((err_state, err_msg));
                    continue;
                }
                last_error = Some((err_state, err_msg));
                fatal = true;
                break;
            }

            connected_output = Some((endpoint, connect_output));
            break;
        }

        if connected_output.is_some() || fatal {
            break;
        }
    }

    let (endpoint, connect_output) = match connected_output {
        Some(pair) => pair,
        None => {
            let (err_state, err_msg) = last_error.unwrap_or((
                "error",
                "Wireless Debugging refused connection on all discovered ports.".to_string(),
            ));
            self.publish_state(WirelessAdbState {
                enabled: true,
                connected: false,
                endpoint: last_endpoint,
                state: err_state.to_string(),
                message: Some(err_msg.clone()),
            }, runtime)
            .await;
            return Err(err_msg);
        }
    };

    let all_matches = list_connected_for_peer(normalized).await.unwrap_or_default();
    let (verified, redundant_serials) = match select_primary_and_redundant_serials(&all_matches) {
        Some((primary, redundant)) => (primary.clone(), redundant),
        None => {
            let (err_state, err_msg) = classify_adb_connect_error(&connect_output);
            self.publish_state(WirelessAdbState {
                enabled: true,
                connected: false,
                endpoint: Some(endpoint),
                state: err_state.to_string(),
                message: Some(err_msg.clone()),
            }, runtime)
            .await;
            return Err(err_msg);
        }
    };

    for dup in redundant_serials {
        let _ = run_adb_command(&["disconnect", &dup]).await;
        info!(serial = %dup, kept = %verified.serial, "Disconnected redundant direct wireless ADB transport");
    }

    self.set_connected_serial(Some(verified.serial.clone())).await;
    let msg = format!("Connected to {}", verified.endpoint);
    info!(endpoint = %verified.endpoint, serial = %verified.serial, "Wireless ADB connected");
    self.publish_state(WirelessAdbState {
        enabled: true,
        connected: true,
        endpoint: Some(verified.endpoint),
        state: "connected".to_string(),
        message: Some(msg.clone()),
    }, runtime)
    .await;
    Ok(msg)
}

pub async fn disconnect_for_peer(&self, peer_ip: IpAddr, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    let normalized = normalize_ip(peer_ip);
    let matches = list_connected_for_peer(normalized).await?;

    let mut disconnected_labels = Vec::new();
    for dev in &matches {
        let _ = run_adb_command(&["disconnect", &dev.serial]).await;
        info!(endpoint = %dev.endpoint, serial = %dev.serial, "Wireless ADB disconnected");
        disconnected_labels.push(dev.endpoint.clone());
    }

    self.set_connected_serial(None).await;
    let msg = if disconnected_labels.is_empty() {
        "Wireless ADB was not connected".to_string()
    } else {
        format!("Disconnected {}", disconnected_labels.join(", "))
    };

    self.publish_state(WirelessAdbState {
        enabled: false,
        connected: false,
        endpoint: None,
        state: "disconnected".to_string(),
        message: Some(msg.clone()),
    }, runtime)
    .await;
    Ok(msg)
}

/// Handles `adb_wireless_report` sent by the phone after attempting to toggle `adb_wifi_enabled`.
pub async fn handle_report(&self, params: &serde_json::Value, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    let enabled = params.get("enabled").and_then(|v| v.as_bool()).unwrap_or(false);
    let permission_granted = params
        .get("permission_granted")
        .and_then(|v| v.as_bool())
        .unwrap_or(true);
    let error = params
        .get("error")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());

    {
        let mut ctrl = self.controller.lock().await;
        ctrl.report_seq += 1;
        ctrl.last_report_permission_granted = Some(permission_granted);
        ctrl.last_report_enabled = Some(enabled);
        ctrl.last_report_error = error.clone();
    }
    self.report_notify.notify_waiters();

    if !permission_granted {
        let msg = error.unwrap_or_else(|| {
            "Grant WRITE_SECURE_SETTINGS once via USB: adb shell pm grant dev.desx android.permission.WRITE_SECURE_SETTINGS".to_string()
        });
        self.publish_state(WirelessAdbState {
            enabled: false,
            connected: false,
            endpoint: None,
            state: "permission_required".to_string(),
            message: Some(msg.clone()),
        }, runtime)
        .await;
        return Ok(msg);
    }

    if let Some(err) = error {
        self.publish_state(WirelessAdbState {
            enabled,
            connected: false,
            endpoint: None,
            state: "error".to_string(),
            message: Some(err.clone()),
        }, runtime)
        .await;
        return Ok(err);
    }

    if !enabled {
        self.publish_state(WirelessAdbState {
            enabled: false,
            connected: false,
            endpoint: None,
            state: "disconnected".to_string(),
            message: Some("Wireless Debugging disabled on phone".to_string()),
        }, runtime)
        .await;
    }

    Ok("Report recorded".to_string())
}

/// Remotely asks the connected phone to enable Wireless Debugging, then discovers and connects.
pub async fn request_remote_enable(&self, peer_ip: IpAddr, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    let normalized = normalize_ip(peer_ip);
    if !is_trusted_peer_ip(&normalized) {
        return Err(format!("Refusing wireless ADB connection to untrusted IP: {normalized}"));
    }

    if let Some(matched) = check_already_connected(normalized).await {
        self.set_connected_serial(Some(matched.serial)).await;
        let msg = format!("Already connected to {}", matched.endpoint);
        self.publish_state(WirelessAdbState {
            enabled: true,
            connected: true,
            endpoint: Some(matched.endpoint),
            state: "connected".to_string(),
            message: Some(msg.clone()),
        }, runtime)
        .await;
        return Ok(msg);
    }

    let start_seq = {
        let mut ctrl = self.controller.lock().await;
        if ctrl.active_remote_wait {
            return Err("Wireless ADB enable request is already in progress".to_string());
        }
        ctrl.active_remote_wait = true;
        ctrl.report_seq
    };

    self.publish_state(WirelessAdbState {
        enabled: false,
        connected: false,
        endpoint: None,
        state: "enabling".to_string(),
        message: Some("Asking phone to enable Wireless Debugging...".to_string()),
    }, runtime)
    .await;

    let result = async {
        self.send_set_enabled_event(true).await?;

        // Give the phone a brief window to either report permission failure or turn on adbd
        let deadline = tokio::time::Instant::now() + Duration::from_secs(3);
        loop {
            let notified = self.report_notify.notified();
            let state_snapshot = {
                let ctrl = self.controller.lock().await;
                if ctrl.report_seq > start_seq {
                    Some((
                        ctrl.last_report_permission_granted,
                        ctrl.last_report_enabled,
                        ctrl.last_report_error.clone(),
                    ))
                } else {
                    None
                }
            };

            if let Some((perm, enabled, err)) = state_snapshot {
                if perm == Some(false) {
                    return Err(err.unwrap_or_else(|| {
                        "WRITE_SECURE_SETTINGS permission is not granted on the phone".to_string()
                    }));
                }
                if let Some(e) = err {
                    return Err(e);
                }
                if enabled == Some(true) {
                    break;
                }
            }

            let remaining = deadline.saturating_duration_since(tokio::time::Instant::now());
            if remaining.is_zero() {
                break;
            }
            let _ = tokio::time::timeout(remaining, notified).await;
        }

        // Wait bounded time for connect (mDNS browse runs up to MDNS_DISCOVER_TIMEOUT <= REMOTE_ENABLE_WAIT_TIMEOUT)
        match tokio::time::timeout(REMOTE_ENABLE_WAIT_TIMEOUT, self.connect_for_peer(normalized, runtime)).await {
            Ok(res) => res,
            Err(_) => {
                let msg = "Timed out waiting for Wireless Debugging on the phone".to_string();
                self.publish_state(WirelessAdbState {
                    enabled: false,
                    connected: false,
                    endpoint: None,
                    state: "error".to_string(),
                    message: Some(msg.clone()),
                }, runtime)
                .await;
                Err(msg)
            }
        }
    }
    .await;

    {
        let mut ctrl = self.controller.lock().await;
        ctrl.active_remote_wait = false;
    }

    if let Err(ref e) = result {
        warn!(error = %e, "Remote wireless ADB enable failed");
    }
    result
}

/// Ensures the authenticated peer IP has an active wireless ADB connection and returns the
/// matched `adb` serial + resolved `ip:port` endpoint.
pub async fn ensure_connected_serial(&self, peer_ip: IpAddr, allow_remote_enable: bool, runtime: &crate::runtime_state::RuntimeState) -> Result<MatchedAdbDevice, String> {
    let normalized = normalize_ip(peer_ip);
    if !is_trusted_peer_ip(&normalized) {
        return Err(format!("Refusing wireless ADB connection to untrusted IP: {normalized}"));
    }

    if let Some(matched) = check_already_connected(normalized).await {
        self.set_connected_serial(Some(matched.serial.clone())).await;
        return Ok(matched);
    }

    if allow_remote_enable {
        self.request_remote_enable(normalized, runtime).await?;
    } else {
        self.connect_for_peer(normalized, runtime).await?;
    }

    check_already_connected(normalized)
        .await
        .ok_or_else(|| "Wireless ADB connected but device serial could not be resolved".to_string())
}

/// Returns a currently connected wireless ADB device for `peer_ip` (strictly requiring
/// an IP match when `peer_ip` is `Some`), or falls back to the cached wireless serial
/// only when `peer_ip` is `None`.
pub async fn resolve_connected_device(&self, peer_ip: Option<IpAddr>) -> Result<MatchedAdbDevice, String> {
    if let Some(ip) = peer_ip {
        let normalized = normalize_ip(ip);
        if let Some(matched) = check_already_connected(normalized).await {
            self.set_connected_serial(Some(matched.serial.clone())).await;
            return Ok(matched);
        }
        return Err(format!(
            "No connected wireless ADB device found for {normalized}"
        ));
    }

    let (cached_serial, cached_endpoint) = {
        let ctrl = self.controller.lock().await;
        (ctrl.connected_serial.clone(), ctrl.state.endpoint.clone())
    };
    if let Some(serial) = cached_serial {
        if let Ok(out) = run_adb_command(&["devices"]).await {
            let still_active = out.lines().any(|line| {
                matches!(parse_adb_device_line(line), Some((s, "device")) if s == serial.as_str())
            });
            if still_active {
                let endpoint = cached_endpoint.unwrap_or_else(|| serial.clone());
                return Ok(MatchedAdbDevice { serial, endpoint });
            }
        }
    }

    Err("No connected wireless ADB device found".to_string())
}

/// Disconnects host `adb` entry for `peer_ip` and asks the phone to turn off Wireless Debugging.
pub async fn request_remote_disable(&self, peer_ip: IpAddr, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    let msg = self.disconnect_for_peer(peer_ip, runtime).await?;
    let _ = self.send_set_enabled_event(false).await;
    Ok(msg)
}

/// Disconnects a specific validated ADB serial (including mDNS `_adb-tls-connect._tcp` serials)
/// and asks the phone to turn off Wireless Debugging when `peer_ip` is unavailable.
pub async fn request_remote_disable_by_serial(&self, serial: &str, runtime: &crate::runtime_state::RuntimeState) -> Result<String, String> {
    let valid_serial = validate_adb_serial(serial)?;
    let _ = run_adb_command(&["disconnect", valid_serial]).await;
    info!(serial = %valid_serial, "Wireless ADB disconnected by serial");

    {
        let mut ctrl = self.controller.lock().await;
        if ctrl.connected_serial.as_deref() == Some(valid_serial) {
            ctrl.connected_serial = None;
        }
    }

    let msg = format!("Disconnected {valid_serial}");
    self.publish_state(WirelessAdbState {
        enabled: false,
        connected: false,
        endpoint: None,
        state: "disconnected".to_string(),
        message: Some(msg.clone()),
    }, runtime)
    .await;
    let _ = self.send_set_enabled_event(false).await;
    Ok(msg)
}

/// Clears only transient states (`enabling` / `discovering` / `connecting`) on WS disconnect.
/// Leaves active `adb` connections untouched so brief WebSocket flaps don't break future scrcpy sessions.
pub async fn reconcile_client_disconnect(&self, runtime: &crate::runtime_state::RuntimeState) {
    let should_reset = {
        let ctrl = self.controller.lock().await;
        matches!(
            ctrl.state.state.as_str(),
            "enabling" | "discovering" | "connecting"
        )
    };
    if should_reset {
        let mut ctrl = self.controller.lock().await;
        ctrl.active_remote_wait = false;
        drop(ctrl);
        self.publish_state(WirelessAdbState::default(), runtime).await;
    }
}

}

#[cfg(test)]
mod tests {
    use super::*;
    use std::str::FromStr;

    #[test]
    fn test_normalize_ip_unmaps_ipv4_mapped_v6() {
        let mapped = IpAddr::from_str("::ffff:192.168.29.40").unwrap();
        let plain = IpAddr::from_str("192.168.29.40").unwrap();
        assert_eq!(normalize_ip(mapped), plain);
        assert_eq!(normalize_ip(plain), plain);

        let v6 = IpAddr::from_str("fe80::1").unwrap();
        assert_eq!(normalize_ip(v6), v6);
    }

    #[test]
    fn test_validate_endpoint() {
        let lan = IpAddr::from_str("192.168.29.40").unwrap();
        let mapped = IpAddr::from_str("::ffff:192.168.29.40").unwrap();
        let wan = IpAddr::from_str("8.8.8.8").unwrap();

        assert_eq!(validate_endpoint(lan, 41235).unwrap().to_string(), "192.168.29.40:41235");
        assert_eq!(validate_endpoint(mapped, 41235).unwrap().to_string(), "192.168.29.40:41235");
        assert!(validate_endpoint(lan, 0).is_err());
        assert!(validate_endpoint(wan, 41235).is_err());
    }

    #[test]
    fn test_parse_adb_devices_for_ip() {
        let sample = "\
List of devices attached
LBN75TE6ZXMFDAYD\tdevice
192.168.29.40:37001\toffline
192.168.29.40:41235\tdevice
192.168.29.99:42000\tdevice
192.168.29.40:43000\tunauthorized
";
        let target = IpAddr::from_str("192.168.29.40").unwrap();
        assert_eq!(
            parse_adb_devices_for_ip(sample, target).as_deref(),
            Some("192.168.29.40:41235")
        );
        assert_eq!(
            parse_all_adb_devices_for_ip(sample, target),
            vec!["192.168.29.40:41235".to_string()]
        );

        let mapped = IpAddr::from_str("::ffff:192.168.29.40").unwrap();
        assert_eq!(
            parse_adb_devices_for_ip(sample, mapped).as_deref(),
            Some("192.168.29.40:41235")
        );

        let other = IpAddr::from_str("10.0.0.5").unwrap();
        assert_eq!(parse_adb_devices_for_ip(sample, other), None);
    }

    #[test]
    fn test_parse_adb_mdns_services_and_matching_serial() {
        let devices = "\
List of devices attached
LBN75TE6ZXMFDAYD\tdevice
adb-LBN75TE6ZXMFDAYD-j5EzQt._adb-tls-connect._tcp\tdevice
adb-OTHERDEVICE-abc123._adb-tls-connect._tcp\tdevice
adb-LBN75TE6ZXMFDAYD-offline._adb-tls-connect._tcp\toffline
192.168.29.40:46247\tdevice
";
        let mdns = "\
List of discovered mdns services
adb-LBN75TE6ZXMFDAYD-j5EzQt\t_adb-tls-connect._tcp\t192.168.29.40:46845
adb-LBN75TE6ZXMFDAYD-pair\t_adb-tls-pairing._tcp\t192.168.29.40:39999
adb-OTHERDEVICE-abc123\t_adb-tls-connect._tcp\t192.168.29.99:41000
adb-LBN75TE6ZXMFDAYD-offline\t_adb-tls-connect._tcp\t192.168.29.40:47000
";
        let target = IpAddr::from_str("192.168.29.40").unwrap();

        assert!(has_mdns_tls_device_serial(devices));
        assert!(matches!(find_mdns_tls_port_for_ip(mdns, target), Some(46845) | Some(47000)));

        let mdns_map = parse_adb_mdns_services(mdns);
        assert!(!mdns_map.contains_key("adb-LBN75TE6ZXMFDAYD-pair._adb-tls-pairing._tcp"));

        let matched = parse_all_adb_devices_with_mdns(devices, mdns, target);
        assert_eq!(
            matched,
            vec![
                MatchedAdbDevice {
                    serial: "adb-LBN75TE6ZXMFDAYD-j5EzQt._adb-tls-connect._tcp".to_string(),
                    endpoint: "192.168.29.40:46845".to_string(),
                },
                MatchedAdbDevice {
                    serial: "192.168.29.40:46247".to_string(),
                    endpoint: "192.168.29.40:46247".to_string(),
                },
            ]
        );
        assert_eq!(find_mdns_pairing_port_for_ip(mdns, target), Some(39999));
    }

    #[test]
    fn test_validate_and_redact_pairing_code() {
        assert_eq!(validate_pairing_code("123456").unwrap(), "123456");
        assert_eq!(validate_pairing_code(" 007420 \n").unwrap(), "007420");
        assert!(validate_pairing_code("12345").is_err());
        assert!(validate_pairing_code("1234567").is_err());
        assert!(validate_pairing_code("12ab56").is_err());
        assert!(validate_pairing_code("").is_err());
        assert_eq!(
            redact_pairing_code("adb pair failed for code 123456!", "123456"),
            "adb pair failed for code ******!"
        );
    }

    #[test]
    fn test_validate_adb_serial() {
        assert_eq!(validate_adb_serial("192.168.29.40:46247").unwrap(), "192.168.29.40:46247");
        assert_eq!(
            validate_adb_serial("adb-LBN75TE6ZXMFDAYD-j5EzQt._adb-tls-connect._tcp").unwrap(),
            "adb-LBN75TE6ZXMFDAYD-j5EzQt._adb-tls-connect._tcp"
        );
        assert_eq!(
            validate_adb_serial("adb-LBN75TE6ZXMFDAYD-j5EzQt (2)._adb-tls-connect._tcp").unwrap(),
            "adb-LBN75TE6ZXMFDAYD-j5EzQt (2)._adb-tls-connect._tcp"
        );
        assert!(validate_adb_serial("").is_err());
        assert!(validate_adb_serial("-d").is_err());
        assert!(validate_adb_serial("-foo._adb-tls-connect._tcp").is_err());
        assert!(validate_adb_serial("192.168.29.40:46247 shell").is_err());
        assert!(validate_adb_serial("adb-foo (2)._adb-tls-connect._tcp\tdevice").is_err());
    }

    #[test]
    fn test_parse_mdns_and_devices_with_spaced_collision_instance() {
        let mdns = "\
List of discovered mdns services
adb-LBN75TE6ZXMFDAYD-j5EzQt (2)\t_adb-tls-connect._tcp\t172.17.125.51:42151
adb-LBN75TE6ZXMFDAYD-j5EzQt\t_adb-tls-connect._tcp\t172.17.125.51:33763
";
        let devices = "\
List of devices attached
LBN75TE6ZXMFDAYD\tdevice
adb-LBN75TE6ZXMFDAYD-j5EzQt (2)._adb-tls-connect._tcp\tdevice
";
        let target = IpAddr::from_str("172.17.125.51").unwrap();

        assert_eq!(find_mdns_tls_ports_for_ip(mdns, target), vec![42151, 33763]);
        assert_eq!(find_mdns_tls_port_for_ip(mdns, target), Some(42151));
        assert!(has_mdns_tls_device_serial(devices));

        let matched = parse_all_adb_devices_with_mdns(devices, mdns, target);
        assert_eq!(
            matched,
            vec![MatchedAdbDevice {
                serial: "adb-LBN75TE6ZXMFDAYD-j5EzQt (2)._adb-tls-connect._tcp".to_string(),
                endpoint: "172.17.125.51:42151".to_string(),
            }]
        );

        assert!(is_retryable_port_error("error", "failed to connect to 172.17.125.51:33763: Connection refused"));
        assert!(!is_retryable_port_error("pair_required", "failed to authenticate"));
    }

    #[test]
    fn test_classify_adb_connect_error() {
        let (state, msg) = classify_adb_connect_error("failed to connect to 192.168.29.40:41235: Connection refused");
        assert_eq!(state, "error");
        assert!(msg.contains("refused"));

        let (state, _) = classify_adb_connect_error("error: failed to authenticate, device not paired");
        assert_eq!(state, "pair_required");

        let (state, _) = classify_adb_connect_error("No route to host");
        assert_eq!(state, "error");

        let (state, msg) = classify_adb_connect_error("");
        assert_eq!(state, "error");
        assert!(!msg.is_empty());
    }

    #[tokio::test]
    async fn test_execute_action_rejects_wireless_adb_without_peer_ip() {
        let app = std::sync::Arc::new(crate::app_state::AppState::new(
            std::sync::Arc::new(crate::identity::DeviceIdentity::new()),
            std::sync::Arc::new(crate::config::Config::default()),
            std::env::temp_dir(),
            crate::runtime_state::RuntimeState::new(),
            crate::channels::DaemonChannels::new(),
            crate::pairing::TrustedDevices::default(),
            None,
            None,
            None,
        ));
        let res = crate::actions::execute_action(&app, "adb_wireless_connect", &serde_json::Value::Null).await;
        assert!(res.is_err());
        assert!(res.unwrap_err().contains("authenticated peer IP"));

        let res2 = crate::actions::execute_action(&app, "adb_wireless_disconnect", &serde_json::Value::Null).await;
        assert!(res2.is_err());
    }

    #[test]
    fn test_select_primary_and_redundant_prefers_mdns_serial() {
        let mdns_dev = MatchedAdbDevice {
            serial: "adb-LBN75TE6ZXMFDAYD-j5EzQt._adb-tls-connect._tcp".to_string(),
            endpoint: "192.168.29.40:39545".to_string(),
        };
        let ip_dev = MatchedAdbDevice {
            serial: "192.168.29.40:39545".to_string(),
            endpoint: "192.168.29.40:39545".to_string(),
        };

        // Even when ip:port appears first, mDNS wins and ip:port is marked redundant
        let both = [ip_dev.clone(), mdns_dev.clone()];
        let (primary, redundant) = select_primary_and_redundant_serials(&both).unwrap();
        assert_eq!(primary.serial, mdns_dev.serial);
        assert_eq!(redundant, vec![ip_dev.serial.clone()]);

        // Single ip:port entry keeps it with nothing marked redundant
        let only_ip = [ip_dev.clone()];
        let (primary_only_ip, redundant_only_ip) = select_primary_and_redundant_serials(&only_ip).unwrap();
        assert_eq!(primary_only_ip.serial, ip_dev.serial);
        assert!(redundant_only_ip.is_empty());

        // Single mDNS entry keeps it with nothing marked redundant
        let only_mdns = [mdns_dev.clone()];
        let (primary_only_mdns, redundant_only_mdns) = select_primary_and_redundant_serials(&only_mdns).unwrap();
        assert_eq!(primary_only_mdns.serial, mdns_dev.serial);
        assert!(redundant_only_mdns.is_empty());

        assert!(select_primary_and_redundant_serials(&[]).is_none());
    }

    #[test]
    fn test_build_pair_args_omits_pairing_code() {
        let args = build_pair_args("192.168.1.10:37001");
        assert_eq!(args, ["pair", "192.168.1.10:37001"]);
    }

    #[test]
    fn test_try_begin_pair_blocks_during_active_remote_wait_and_pairing() {
        let mut ctrl = WirelessAdbController {
            active_remote_wait: true,
            ..Default::default()
        };
        assert!(try_begin_pair(&mut ctrl).is_err());

        ctrl.active_remote_wait = false;
        let first = try_begin_pair(&mut ctrl);
        assert!(first.is_ok());
        assert_eq!(ctrl.state.state, "pairing");
        assert!(try_begin_pair(&mut ctrl).is_err());
    }

    #[tokio::test]
    async fn test_resolve_connected_device_does_not_leak_cached_serial_for_other_peer() {
        let svc = WirelessAdbService::new();
        // Point peer_ip at an unroutable TEST-NET-3 address that cannot match any real adb device.
        let unmatched_ip: IpAddr = "203.0.113.250".parse().unwrap();
        let res = svc.resolve_connected_device(Some(unmatched_ip)).await;
        assert!(res.is_err());
        assert!(res.unwrap_err().contains("203.0.113.250"));
    }
}

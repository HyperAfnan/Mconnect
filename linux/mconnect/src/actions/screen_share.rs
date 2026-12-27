use crate::actions::wireless_adb;
use crate::config::ScreenShareConfig;
use crate::runtime_state;
use serde::{Deserialize, Serialize};
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::Command;
use tokio::sync::{oneshot, Mutex};
use tracing::{debug, info, warn};

const MAX_SIZE_MIN: u32 = 360;
const MAX_SIZE_MAX: u32 = 4096;
const MAX_FPS_MIN: u32 = 1;
const MAX_FPS_MAX: u32 = 120;
const BITRATE_MBPS_MIN: u32 = 1;
const BITRATE_MBPS_MAX: u32 = 50;
const STOP_GRACE_PERIOD: Duration = Duration::from_secs(2);
const MAX_STDERR_LINES: usize = 12;
const SYSTEMD_ENV_TIMEOUT: Duration = Duration::from_secs(2);
const DISPLAY_ENV_KEYS: &[&str] = &[
    "WAYLAND_DISPLAY",
    "DISPLAY",
    "NIRI_SOCKET",
    "XDG_SESSION_TYPE",
    "XDG_CURRENT_DESKTOP",
    "XDG_RUNTIME_DIR",
];

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ScreenShareState {
    pub active: bool,
    pub serial: Option<String>,
    pub endpoint: Option<String>,
    pub pid: Option<u32>,
    pub state: String,
    pub message: Option<String>,
}

impl Default for ScreenShareState {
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

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ScreenShareOptions {
    pub max_size: u32,
    pub max_fps: u32,
    pub video_bit_rate_mbps: u32,
    pub audio: bool,
    pub stay_awake: bool,
    pub turn_screen_off: bool,
    pub view_only: bool,
    pub new_display: bool,
    pub new_display_spec: Option<String>,
}

/// Validates `<width>x<height>` or `<width>x<height>/<dpi>` for `scrcpy --new-display`.
pub fn validate_display_spec(raw: &str) -> Result<String, String> {
    let trimmed = raw.trim();
    let (dims, dpi_opt) = match trimmed.split_once('/') {
        Some((d, dpi)) => (d, Some(dpi)),
        None => (trimmed, None),
    };
    let (w_str, h_str) = dims
        .split_once('x')
        .ok_or_else(|| format!("Invalid display spec '{trimmed}' (expected WxH or WxH/DPI)"))?;
    let w: u32 = w_str
        .parse()
        .map_err(|_| format!("Invalid display width in '{trimmed}'"))?;
    let h: u32 = h_str
        .parse()
        .map_err(|_| format!("Invalid display height in '{trimmed}'"))?;
    if !(360..=3840).contains(&w) || !(360..=3840).contains(&h) {
        return Err(format!("Display dimensions out of range in '{trimmed}' (360..=3840)"));
    }
    if let Some(dpi_str) = dpi_opt {
        let dpi: u32 = dpi_str
            .parse()
            .map_err(|_| format!("Invalid display DPI in '{trimmed}'"))?;
        if !(72..=640).contains(&dpi) {
            return Err(format!("Display DPI out of range in '{trimmed}' (72..=640)"));
        }
        Ok(format!("{w}x{h}/{dpi}"))
    } else {
        Ok(format!("{w}x{h}"))
    }
}

impl ScreenShareOptions {
    pub fn from_config_and_params(
        cfg: &ScreenShareConfig,
        params: &serde_json::Value,
    ) -> Result<Self, String> {
        let max_size = params
            .get("max_size")
            .and_then(|v| v.as_u64())
            .map(|v| v as u32)
            .unwrap_or(cfg.max_size);
        if max_size != 0 && !(MAX_SIZE_MIN..=MAX_SIZE_MAX).contains(&max_size) {
            return Err(format!(
                "Invalid max_size '{max_size}' (expected 0 or {MAX_SIZE_MIN}..={MAX_SIZE_MAX})"
            ));
        }

        let max_fps = params
            .get("max_fps")
            .and_then(|v| v.as_u64())
            .map(|v| v as u32)
            .unwrap_or(cfg.max_fps);
        if !(MAX_FPS_MIN..=MAX_FPS_MAX).contains(&max_fps) {
            return Err(format!(
                "Invalid max_fps '{max_fps}' (expected {MAX_FPS_MIN}..={MAX_FPS_MAX})"
            ));
        }

        let video_bit_rate_mbps = params
            .get("video_bit_rate_mbps")
            .and_then(|v| v.as_u64())
            .map(|v| v as u32)
            .unwrap_or(cfg.video_bit_rate_mbps);
        if !(BITRATE_MBPS_MIN..=BITRATE_MBPS_MAX).contains(&video_bit_rate_mbps) {
            return Err(format!(
                "Invalid video_bit_rate_mbps '{video_bit_rate_mbps}' (expected {BITRATE_MBPS_MIN}..={BITRATE_MBPS_MAX})"
            ));
        }

        let audio = params
            .get("audio")
            .and_then(|v| v.as_bool())
            .unwrap_or(cfg.audio);
        let stay_awake = params
            .get("stay_awake")
            .and_then(|v| v.as_bool())
            .unwrap_or(cfg.stay_awake);
        let turn_screen_off = params
            .get("turn_screen_off")
            .and_then(|v| v.as_bool())
            .unwrap_or(cfg.turn_screen_off);
        let view_only = params
            .get("view_only")
            .and_then(|v| v.as_bool())
            .unwrap_or(cfg.view_only);
        let new_display = params
            .get("new_display")
            .and_then(|v| v.as_bool())
            .unwrap_or(cfg.new_display);
        let raw_spec = params
            .get("new_display_spec")
            .and_then(|v| v.as_str())
            .map(|s| s.to_string())
            .or_else(|| cfg.new_display_spec.clone());
        let new_display_spec = match raw_spec {
            Some(s) if !s.trim().is_empty() => Some(validate_display_spec(&s)?),
            _ => None,
        };

        Ok(Self {
            max_size,
            max_fps,
            video_bit_rate_mbps,
            audio,
            stay_awake,
            turn_screen_off,
            view_only,
            new_display,
            new_display_spec,
        })
    }
}

/// Sanitizes device names for use as `--window-title` (strips control chars, caps length).
pub fn sanitize_window_title(device_name: Option<&str>) -> String {
    let cleaned: String = device_name
        .unwrap_or("")
        .chars()
        .filter(|c| !c.is_control())
        .take(48)
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.is_empty() {
        "MConnect Screen".to_string()
    } else {
        format!("MConnect — {trimmed}")
    }
}

/// Builds the strictly allowlisted `scrcpy 5.1` argument vector.
pub fn build_scrcpy_args(serial: &str, title: &str, opts: &ScreenShareOptions) -> Vec<String> {
    let mut args = vec![
        "-s".to_string(),
        serial.to_string(),
        "--window-title".to_string(),
        title.to_string(),
    ];
    if opts.new_display {
        if let Some(ref spec) = opts.new_display_spec {
            args.push(format!("--new-display={spec}"));
        } else {
            args.push("--new-display".to_string());
        }
    } else if opts.max_size > 0 {
        args.push("-m".to_string());
        args.push(opts.max_size.to_string());
    }
    args.push("--max-fps".to_string());
    args.push(opts.max_fps.to_string());
    args.push("-b".to_string());
    args.push(format!("{}M", opts.video_bit_rate_mbps));

    if !opts.audio {
        args.push("--no-audio".to_string());
    }
    if opts.stay_awake {
        args.push("-w".to_string());
    }
    if opts.turn_screen_off {
        args.push("-S".to_string());
    }
    if opts.view_only {
        args.push("-n".to_string());
    }
    args
}

/// Filters `systemctl --user show-environment` output to allowlisted display keys with non-empty values.
pub fn parse_systemd_env(output: &str) -> Vec<(String, String)> {
    let mut vars = Vec::new();
    for line in output.lines() {
        let Some((key, value)) = line.split_once('=') else {
            continue;
        };
        let key = key.trim();
        let value = value.trim();
        if !value.is_empty() && DISPLAY_ENV_KEYS.contains(&key) {
            vars.push((key.to_string(), value.to_string()));
        }
    }
    vars
}

#[cfg(unix)]
fn is_unix_socket(path: &Path) -> bool {
    use std::os::unix::fs::FileTypeExt;
    std::fs::symlink_metadata(path)
        .map(|m| m.file_type().is_socket())
        .unwrap_or(false)
}

#[cfg(not(unix))]
fn is_unix_socket(_path: &Path) -> bool {
    false
}

/// Scans `runtime_dir` for `wayland-*` sockets and `x11_dir` for `X<digits>` sockets.
pub fn detect_display_sockets(runtime_dir: Option<&Path>, x11_dir: &Path) -> Vec<(String, String)> {
    let mut vars = Vec::new();

    if let Some(dir) = runtime_dir {
        if let Ok(entries) = std::fs::read_dir(dir) {
            let mut wayland_names: Vec<String> = entries
                .filter_map(|e| e.ok())
                .filter_map(|e| {
                    let name = e.file_name().into_string().ok()?;
                    if name.starts_with("wayland-")
                        && !name.ends_with(".lock")
                        && is_unix_socket(&e.path())
                    {
                        Some(name)
                    } else {
                        None
                    }
                })
                .collect();
            wayland_names.sort();
            if let Some(name) = wayland_names.into_iter().next() {
                vars.push(("WAYLAND_DISPLAY".to_string(), name));
                vars.push(("XDG_RUNTIME_DIR".to_string(), dir.display().to_string()));
            }
        }
    }

    if let Ok(entries) = std::fs::read_dir(x11_dir) {
        let mut x_displays: Vec<(u32, String)> = entries
            .filter_map(|e| e.ok())
            .filter_map(|e| {
                let name = e.file_name().into_string().ok()?;
                let num_str = name.strip_prefix('X')?;
                if num_str.is_empty() || !num_str.chars().all(|c| c.is_ascii_digit()) {
                    return None;
                }
                if !is_unix_socket(&e.path()) {
                    return None;
                }
                let num = num_str.parse::<u32>().ok()?;
                Some((num, format!(":{num_str}")))
            })
            .collect();
        x_displays.sort_by_key(|(num, _)| *num);
        if let Some((_, display)) = x_displays.into_iter().next() {
            vars.push(("DISPLAY".to_string(), display));
        }
    }

    vars
}

fn current_env_has_live_wayland(runtime_dir: Option<&Path>) -> bool {
    let Ok(val) = std::env::var("WAYLAND_DISPLAY") else {
        return false;
    };
    if val.trim().is_empty() {
        return false;
    }
    match runtime_dir {
        Some(dir) => is_unix_socket(&dir.join(val.trim())),
        None => true,
    }
}

fn current_env_has_live_x11() -> bool {
    let Ok(val) = std::env::var("DISPLAY") else {
        return false;
    };
    let trimmed = val.trim();
    if trimmed.is_empty() {
        return false;
    }
    if let Some(rest) = trimmed.strip_prefix(':') {
        let display_num = rest.split('.').next().unwrap_or("");
        if !display_num.is_empty() && display_num.chars().all(|c| c.is_ascii_digit()) {
            return is_unix_socket(&PathBuf::from(format!("/tmp/.X11-unix/X{display_num}")));
        }
    }
    true
}

/// Resolves live display environment variables for `scrcpy`, falling back to
/// `systemctl --user show-environment` and Unix socket scanning when `mconnect`
/// started before the graphical session or after a compositor restart.
async fn resolve_display_env() -> Result<Vec<(String, String)>, String> {
    let runtime_dir = std::env::var_os("XDG_RUNTIME_DIR").map(PathBuf::from);
    let has_wayland = current_env_has_live_wayland(runtime_dir.as_deref());
    let has_x11 = current_env_has_live_x11();

    if has_wayland && has_x11 {
        return Ok(Vec::new());
    }

    let mut overrides: std::collections::BTreeMap<String, String> = std::collections::BTreeMap::new();

    // Query `systemctl --user show-environment` with a short timeout
    let systemd_out = tokio::time::timeout(
        SYSTEMD_ENV_TIMEOUT,
        Command::new("systemctl")
            .args(["--user", "show-environment"])
            .stdin(Stdio::null())
            .stderr(Stdio::null())
            .output(),
    )
    .await;

    if let Ok(Ok(output)) = systemd_out {
        if output.status.success() {
            let stdout = String::from_utf8_lossy(&output.stdout);
            for (k, v) in parse_systemd_env(&stdout) {
                overrides.entry(k).or_insert(v);
            }
        }
    }

    let effective_runtime = overrides
        .get("XDG_RUNTIME_DIR")
        .map(PathBuf::from)
        .or_else(|| runtime_dir.clone());

    let resolved_wayland = has_wayland || overrides.contains_key("WAYLAND_DISPLAY");
    let resolved_x11 = has_x11 || overrides.contains_key("DISPLAY");

    if !resolved_wayland && !resolved_x11 {
        let detected = detect_display_sockets(effective_runtime.as_deref(), Path::new("/tmp/.X11-unix"));
        for (k, v) in detected {
            overrides.entry(k).or_insert(v);
        }
    }

    let final_has_wayland = has_wayland || overrides.contains_key("WAYLAND_DISPLAY");
    let final_has_x11 = has_x11 || overrides.contains_key("DISPLAY");
    if !final_has_wayland && !final_has_x11 {
        return Err(
            "No Wayland or X11 display available for scrcpy (is a graphical session running?)"
                .to_string(),
        );
    }

    let result: Vec<(String, String)> = overrides.into_iter().collect();
    if !result.is_empty() {
        let keys: Vec<&str> = result.iter().map(|(k, _)| k.as_str()).collect();
        debug!(keys = ?keys, "Resolved display environment overrides for scrcpy");
    }
    Ok(result)
}

/// Picks the most informative error line from `scrcpy` stderr.
/// Prefers the first `ERROR:` line (avoids misleading cascades like SDL -> adb start-server),
/// then the last `WARN:` line (e.g. `WARN: Device disconnected`), then the last line.
pub fn select_scrcpy_error(lines: &[String], exit_status: Option<&str>) -> String {
    if let Some(err) = lines.iter().find(|l| l.starts_with("ERROR:")) {
        return err.clone();
    }
    if let Some(warn_line) = lines.iter().rev().find(|l| l.starts_with("WARN:")) {
        return warn_line.clone();
    }
    if let Some(last) = lines.last() {
        return last.clone();
    }
    match exit_status {
        Some(status) => format!("scrcpy exited unexpectedly ({status})"),
        None => "scrcpy exited unexpectedly".to_string(),
    }
}

struct ScreenShareController {
    state: ScreenShareState,
    config: ScreenShareConfig,
    state_watch: Option<crate::channels::StateWatchers>,
    stop_tx: Option<oneshot::Sender<()>>,
    done_rx: Option<oneshot::Receiver<()>>,
}

impl Default for ScreenShareController {
    fn default() -> Self {
        Self {
            state: ScreenShareState::default(),
            config: ScreenShareConfig::default(),
            state_watch: None,
            stop_tx: None,
            done_rx: None,
        }
    }
}

/// Owns scrcpy screen-sharing state, config, and lifecycle channels (no global singleton).
#[derive(Default)]
pub struct ScreenShareService {
    controller: Mutex<ScreenShareController>,
}

impl ScreenShareService {
    pub fn new() -> Self {
        Self::default()
    }

    pub async fn init(&self, state_watch: crate::channels::StateWatchers, config: ScreenShareConfig) {
        let mut ctrl = self.controller.lock().await;
        ctrl.state_watch = Some(state_watch);
        ctrl.config = config;
        info!(
            enabled = ctrl.config.enabled,
            max_size = ctrl.config.max_size,
            max_fps = ctrl.config.max_fps,
            bitrate_mbps = ctrl.config.video_bit_rate_mbps,
            "Screen share controller initialized (scrcpy launcher)"
        );
    }

    async fn publish_state(&self, next: ScreenShareState, runtime: &crate::runtime_state::RuntimeState) {
        let state_watch = {
            let mut ctrl = self.controller.lock().await;
            ctrl.state = next.clone();
            ctrl.state_watch.clone()
        };

        runtime.set_screen_share_state(runtime_state::ScreenShareRuntimeInfo {
            active: next.active,
            serial: next.serial.clone(),
            endpoint: next.endpoint.clone(),
            pid: next.pid,
            state: next.state.clone(),
            message: next.message.clone(),
        });

        if let Some(watch) = state_watch {
            watch.publish_screen_share(next);
        }
    }

    pub async fn get_state(&self) -> ScreenShareState {
        self.controller.lock().await.state.clone()
    }
}

#[cfg(unix)]
fn send_sigterm(pid: u32) {
    unsafe extern "C" {
        fn kill(pid: i32, sig: i32) -> i32;
    }
    const SIGTERM: i32 = 15;
    unsafe {
        let _ = kill(pid as i32, SIGTERM);
    }
}

fn try_begin_start(
    ctrl: &mut ScreenShareController,
    params: &serde_json::Value,
) -> Result<(ScreenShareOptions, Option<crate::channels::StateWatchers>, ScreenShareState), String> {
    if !ctrl.config.enabled {
        return Err("Screen sharing is disabled in config.toml ([screen_share].enabled = false)".to_string());
    }
    if ctrl.state.active || matches!(ctrl.state.state.as_str(), "connecting" | "stopping") {
        return Err(match ctrl.state.endpoint.as_deref() {
            Some(ep) => format!("Screen sharing is already active ({ep})"),
            None => "Screen sharing is already starting or stopping".to_string(),
        });
    }
    let opts = ScreenShareOptions::from_config_and_params(&ctrl.config, params)?;
    let next = ScreenShareState {
        active: false,
        serial: None,
        endpoint: None,
        pid: None,
        state: "connecting".to_string(),
        message: Some("Preparing wireless ADB connection...".to_string()),
    };
    ctrl.state = next.clone();
    Ok((opts, ctrl.state_watch.clone(), next))
}

fn broadcast_state_snapshot(
    state_watch: Option<crate::channels::StateWatchers>,
    next: &ScreenShareState,
    runtime: &crate::runtime_state::RuntimeState,
) {
    runtime.set_screen_share_state(runtime_state::ScreenShareRuntimeInfo {
        active: next.active,
        serial: next.serial.clone(),
        endpoint: next.endpoint.clone(),
        pid: next.pid,
        state: next.state.clone(),
        message: next.message.clone(),
    });

    if let Some(watch) = state_watch {
        watch.publish_screen_share(next.clone());
    }
}

/// Decision for a `screen_share_stop` request.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ScreenShareStopPlan {
    /// Nothing is being shared: reply "not active" without touching ADB, Wireless
    /// Debugging, or client events.
    InactiveNoOp,
    /// An active session must be torn down, then wireless ADB disabled for its endpoint.
    StopAndDisableAdb,
}

/// Gates the collateral wireless-ADB disable behind an actual screen-share session.
///
/// A stale stop request (for example a tile tap after the scrcpy window was closed
/// manually) has no session to tear down, so it must not run `adb disconnect`, broadcast
/// `adb_wireless_set_enabled { enabled: false }`, or mutate wireless-ADB state.
fn plan_screen_share_stop(state_active: bool, has_stop_handle: bool) -> ScreenShareStopPlan {
    if state_active || has_stop_handle {
        ScreenShareStopPlan::StopAndDisableAdb
    } else {
        ScreenShareStopPlan::InactiveNoOp
    }
}

impl ScreenShareService {
    pub async fn start_for_peer(
        self: &Arc<Self>,
        peer_ip: IpAddr,
        params: &serde_json::Value,
        allow_remote_enable: bool,
        adb: &Arc<wireless_adb::WirelessAdbService>,
        runtime: &crate::runtime_state::RuntimeState,
    ) -> Result<String, String> {
        let (opts, connecting_tx, connecting_state) = {
            let mut ctrl = self.controller.lock().await;
            try_begin_start(&mut ctrl, params)?
        };
        broadcast_state_snapshot(connecting_tx, &connecting_state, runtime);

        let matched = match adb
            .ensure_connected_serial(peer_ip, allow_remote_enable, runtime)
            .await
        {
            Ok(m) => m,
            Err(err) => {
                self.publish_state(
                    ScreenShareState {
                        active: false,
                        serial: None,
                        endpoint: None,
                        pid: None,
                        state: "error".to_string(),
                        message: Some(err.clone()),
                    },
                    runtime,
                )
                .await;
                return Err(err);
            }
        };

        let display_env = match resolve_display_env().await {
            Ok(env) => env,
            Err(err) => {
                self.publish_state(
                    ScreenShareState {
                        active: false,
                        serial: Some(matched.serial),
                        endpoint: Some(matched.endpoint),
                        pid: None,
                        state: "error".to_string(),
                        message: Some(err.clone()),
                    },
                    runtime,
                )
                .await;
                return Err(err);
            }
        };

        let client_name = runtime.get_connected_client_name();
        let title = sanitize_window_title(client_name.as_deref());
        let args = build_scrcpy_args(&matched.serial, &title, &opts);

        let mut cmd = Command::new("scrcpy");
        cmd.args(&args)
            .envs(display_env.iter().map(|(k, v)| (k.as_str(), v.as_str())))
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::piped())
            .kill_on_drop(true);

        let mut child = match cmd.spawn() {
            Ok(c) => c,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                let msg = "scrcpy binary not found on host PATH".to_string();
                self.publish_state(
                    ScreenShareState {
                        active: false,
                        serial: Some(matched.serial),
                        endpoint: Some(matched.endpoint),
                        pid: None,
                        state: "error".to_string(),
                        message: Some(msg.clone()),
                    },
                    runtime,
                )
                .await;
                return Err(msg);
            }
            Err(e) => {
                let msg = format!("Failed to start scrcpy: {e}");
                self.publish_state(
                    ScreenShareState {
                        active: false,
                        serial: Some(matched.serial),
                        endpoint: Some(matched.endpoint),
                        pid: None,
                        state: "error".to_string(),
                        message: Some(msg.clone()),
                    },
                    runtime,
                )
                .await;
                return Err(msg);
            }
        };

        let pid = child.id();
        let stderr_tail = Arc::new(Mutex::new(Vec::<String>::new()));
        let stderr_task = child.stderr.take().map(|stderr| {
            let tail_clone = Arc::clone(&stderr_tail);
            tokio::spawn(async move {
                let mut lines = BufReader::new(stderr).lines();
                while let Ok(Some(line)) = lines.next_line().await {
                    let trimmed = line.trim();
                    if trimmed.is_empty() {
                        continue;
                    }
                    let mut tail = tail_clone.lock().await;
                    if tail.len() >= MAX_STDERR_LINES {
                        tail.remove(0);
                    }
                    tail.push(trimmed.to_string());
                }
            })
        });

        let (stop_tx, stop_rx) = oneshot::channel::<()>();
        let (done_tx, done_rx) = oneshot::channel::<()>();

        {
            let mut ctrl = self.controller.lock().await;
            ctrl.stop_tx = Some(stop_tx);
            ctrl.done_rx = Some(done_rx);
        }

        let start_msg = format!("Sharing screen from {}", matched.endpoint);
        info!(
            serial = %matched.serial,
            endpoint = %matched.endpoint,
            pid = ?pid,
            max_size = opts.max_size,
            max_fps = opts.max_fps,
            bitrate_mbps = opts.video_bit_rate_mbps,
            "Started scrcpy screen share session"
        );

        self.publish_state(
            ScreenShareState {
                active: true,
                serial: Some(matched.serial.clone()),
                endpoint: Some(matched.endpoint.clone()),
                pid,
                state: "active".to_string(),
                message: Some(start_msg.clone()),
            },
            runtime,
        )
        .await;

        let watch_serial = matched.serial;
        let watch_endpoint = matched.endpoint;
        let svc = Arc::clone(self);
        let rt = runtime.clone();
        tokio::spawn(async move {
            let mut stopped_by_user = false;
            let exit_status = tokio::select! {
                status = child.wait() => status.ok(),
                _ = stop_rx => {
                    stopped_by_user = true;
                    #[cfg(unix)]
                    if let Some(p) = pid {
                        send_sigterm(p);
                    }
                    match tokio::time::timeout(STOP_GRACE_PERIOD, child.wait()).await {
                        Ok(res) => res.ok(),
                        Err(_) => {
                            warn!(pid = ?pid, "scrcpy did not exit after SIGTERM; sending SIGKILL");
                            let _ = child.kill().await;
                            child.wait().await.ok()
                        }
                    }
                }
            };

            if let Some(handle) = stderr_task {
                if !stopped_by_user {
                    let _ = tokio::time::timeout(Duration::from_millis(500), handle).await;
                } else {
                    handle.abort();
                }
            }

            let (err_snippet, full_stderr) =
                if !stopped_by_user && !exit_status.map(|s| s.success()).unwrap_or(false) {
                    let tail = stderr_tail.lock().await;
                    let status_str = exit_status.map(|s| s.to_string());
                    let selected = select_scrcpy_error(&tail, status_str.as_deref());
                    let joined = tail.join(" | ");
                    (Some(selected), joined)
                } else {
                    (None, String::new())
                };

            {
                let mut ctrl = svc.controller.lock().await;
                ctrl.stop_tx = None;
                ctrl.done_rx = None;
            }

            if let Some(err_msg) = err_snippet {
                warn!(
                    serial = %watch_serial,
                    error = %err_msg,
                    stderr = %full_stderr,
                    "scrcpy session ended with error"
                );
                svc.publish_state(
                    ScreenShareState {
                        active: false,
                        serial: None,
                        endpoint: Some(watch_endpoint),
                        pid: None,
                        state: "error".to_string(),
                        message: Some(err_msg),
                    },
                    &rt,
                )
                .await;
            } else {
                info!(serial = %watch_serial, stopped_by_user, "scrcpy session stopped");
                svc.publish_state(
                    ScreenShareState {
                        active: false,
                        serial: None,
                        endpoint: None,
                        pid: None,
                        state: "idle".to_string(),
                        message: Some(if stopped_by_user {
                            "Screen sharing stopped".to_string()
                        } else {
                            "Screen sharing window closed".to_string()
                        }),
                    },
                    &rt,
                )
                .await;
            }

            let _ = done_tx.send(());
        });

        Ok(start_msg)
    }

    pub async fn stop(&self) -> Result<String, String> {
        let (stop_tx, done_rx) = {
            let mut ctrl = self.controller.lock().await;
            let stop_tx = ctrl.stop_tx.take();
            let done_rx = ctrl.done_rx.take();
            if stop_tx.is_none() {
                return Ok("Screen sharing is not active".to_string());
            }
            ctrl.state.state = "stopping".to_string();
            (stop_tx, done_rx)
        };

        if let Some(tx) = stop_tx {
            let _ = tx.send(());
        }
        if let Some(rx) = done_rx {
            let _ = tokio::time::timeout(STOP_GRACE_PERIOD + Duration::from_secs(2), rx).await;
        }

        Ok("Screen sharing stopped".to_string())
    }

    pub async fn stop_and_disable_adb(
        &self,
        peer_ip: Option<IpAddr>,
        adb: &wireless_adb::WirelessAdbService,
        runtime: &crate::runtime_state::RuntimeState,
    ) -> Result<String, String> {
        let (plan, active_endpoint, active_serial) = {
            let ctrl = self.controller.lock().await;
            (
                plan_screen_share_stop(ctrl.state.active, ctrl.stop_tx.is_some()),
                ctrl.state.endpoint.clone(),
                ctrl.state.serial.clone(),
            )
        };

        if plan == ScreenShareStopPlan::InactiveNoOp {
            debug!(peer = ?peer_ip, "Ignoring screen_share_stop: no active screen share session");
            return Ok("Screen sharing is not active".to_string());
        }

        let _ = self.stop().await;

        // Only reached for an active session: disable wireless ADB for the endpoint/serial
        // (and peer, when known) that belonged to that session.
        let adb_msg = disable_wireless_adb(
            adb,
            runtime,
            peer_ip,
            active_endpoint.as_deref(),
            active_serial.as_deref(),
        )
        .await;
        match adb_msg {
            Some(_) => Ok("Screen sharing stopped and wireless debugging disabled".to_string()),
            None => Ok("Screen sharing stopped".to_string()),
        }
    }

    pub async fn stop_and_power_off(
        &self,
        peer_ip: Option<IpAddr>,
        adb: &wireless_adb::WirelessAdbService,
        runtime: &crate::runtime_state::RuntimeState,
    ) -> Result<String, String> {
        let (was_active, active_serial, active_endpoint) = {
            let ctrl = self.controller.lock().await;
            (
                ctrl.state.active || ctrl.stop_tx.is_some(),
                ctrl.state.serial.clone(),
                ctrl.state.endpoint.clone(),
            )
        };

        if was_active {
            let _ = self.stop().await;
        }

        let (serial, label) = match adb.resolve_connected_device(peer_ip).await {
            Ok(matched) => (matched.serial, matched.endpoint),
            Err(err) => match active_serial.clone() {
                Some(s) => {
                    let lbl = active_endpoint.clone().unwrap_or_else(|| s.clone());
                    (s, lbl)
                }
                None => {
                    let _ = disable_wireless_adb(
                        adb,
                        runtime,
                        peer_ip,
                        active_endpoint.as_deref(),
                        active_serial.as_deref(),
                    )
                    .await;
                    return Err(if was_active {
                        format!("Screen sharing stopped and wireless debugging disabled, but failed to turn off screen: {err}")
                    } else {
                        err
                    });
                }
            },
        };

        let sleep_res = wireless_adb::send_sleep_key(&serial).await;
        let _ = disable_wireless_adb(adb, runtime, peer_ip, active_endpoint.as_deref(), Some(&serial)).await;
        sleep_res?;

        if was_active {
            Ok(format!("Screen sharing stopped, keyevent 223 sent to {label}, and wireless debugging disabled"))
        } else {
            Ok(format!("Screen sharing was not active; keyevent 223 sent to {label} and wireless debugging disabled"))
        }
    }

    pub async fn shutdown(&self) {
        let _ = self.stop().await;
    }
}

async fn disable_wireless_adb(
    adb: &wireless_adb::WirelessAdbService,
    runtime: &crate::runtime_state::RuntimeState,
    peer_ip: Option<IpAddr>,
    fallback_endpoint: Option<&str>,
    fallback_serial: Option<&str>,
) -> Option<String> {
    if let Some(ip) = peer_ip {
        return adb.request_remote_disable(ip, runtime).await.ok();
    }
    if let Some(ep) = fallback_endpoint {
        if let Ok(addr) = ep.parse::<std::net::SocketAddr>() {
            return adb.request_remote_disable(addr.ip(), runtime).await.ok();
        }
    }
    if let Some(serial) = fallback_serial {
        if let Ok(addr) = serial.parse::<std::net::SocketAddr>() {
            return adb.request_remote_disable(addr.ip(), runtime).await.ok();
        }
        return adb.request_remote_disable_by_serial(serial, runtime).await.ok();
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn test_options_defaults_and_overrides() {
        let cfg = ScreenShareConfig::default();
        let opts = ScreenShareOptions::from_config_and_params(&cfg, &serde_json::Value::Null).unwrap();
        assert_eq!(opts.max_size, 1280);
        assert_eq!(opts.max_fps, 60);
        assert_eq!(opts.video_bit_rate_mbps, 8);
        assert!(opts.audio);
        assert!(opts.stay_awake);
        assert!(!opts.turn_screen_off);
        assert!(!opts.view_only);

        let params = json!({
            "max_size": 0,
            "max_fps": 30,
            "video_bit_rate_mbps": 12,
            "audio": false,
            "turn_screen_off": true,
            "view_only": true
        });
        let overridden = ScreenShareOptions::from_config_and_params(&cfg, &params).unwrap();
        assert_eq!(overridden.max_size, 0);
        assert_eq!(overridden.max_fps, 30);
        assert_eq!(overridden.video_bit_rate_mbps, 12);
        assert!(!overridden.audio);
        assert!(overridden.turn_screen_off);
        assert!(overridden.view_only);
    }

    #[test]
    fn test_options_reject_out_of_range_values() {
        let cfg = ScreenShareConfig::default();
        assert!(ScreenShareOptions::from_config_and_params(&cfg, &json!({ "max_size": 100 })).is_err());
        assert!(ScreenShareOptions::from_config_and_params(&cfg, &json!({ "max_size": 9999 })).is_err());
        assert!(ScreenShareOptions::from_config_and_params(&cfg, &json!({ "max_fps": 0 })).is_err());
        assert!(ScreenShareOptions::from_config_and_params(&cfg, &json!({ "max_fps": 240 })).is_err());
        assert!(ScreenShareOptions::from_config_and_params(&cfg, &json!({ "video_bit_rate_mbps": 0 })).is_err());
        assert!(ScreenShareOptions::from_config_and_params(&cfg, &json!({ "video_bit_rate_mbps": 100 })).is_err());
    }

    #[test]
    fn test_sanitize_window_title() {
        assert_eq!(sanitize_window_title(None), "MConnect Screen");
        assert_eq!(sanitize_window_title(Some("  \n\t ")), "MConnect Screen");
        assert_eq!(
            sanitize_window_title(Some("realme\nRMX3868\u{0007}")),
            "MConnect — realmeRMX3868"
        );
        let long = "a".repeat(80);
        let title = sanitize_window_title(Some(&long));
        assert!(title.starts_with("MConnect — "));
        assert_eq!(title.chars().count(), "MConnect — ".chars().count() + 48);
    }

    #[test]
    fn test_build_scrcpy_args() {
        let opts = ScreenShareOptions {
            max_size: 1280,
            max_fps: 60,
            video_bit_rate_mbps: 8,
            audio: false,
            stay_awake: true,
            turn_screen_off: true,
            view_only: true,
            new_display: false,
            new_display_spec: None,
        };
        let args = build_scrcpy_args("192.168.29.40:46247", "MConnect — Phone", &opts);
        assert_eq!(
            args,
            vec![
                "-s",
                "192.168.29.40:46247",
                "--window-title",
                "MConnect — Phone",
                "-m",
                "1280",
                "--max-fps",
                "60",
                "-b",
                "8M",
                "--no-audio",
                "-w",
                "-S",
                "-n",
            ]
        );

        let native_opts = ScreenShareOptions {
            max_size: 0,
            max_fps: 30,
            video_bit_rate_mbps: 10,
            audio: true,
            stay_awake: false,
            turn_screen_off: false,
            view_only: false,
            new_display: true,
            new_display_spec: Some("1920x1080/320".to_string()),
        };
        let native_args = build_scrcpy_args("adb-SER._adb-tls-connect._tcp", "MConnect Screen", &native_opts);
        assert!(!native_args.contains(&"-m".to_string()));
        assert!(native_args.contains(&"--new-display=1920x1080/320".to_string()));
        assert!(!native_args.contains(&"--no-audio".to_string()));
        assert!(!native_args.contains(&"-w".to_string()));
        assert!(!native_args.contains(&"-S".to_string()));
        assert!(!native_args.contains(&"-n".to_string()));
    }

    #[test]
    fn test_validate_display_spec() {
        assert_eq!(validate_display_spec("1920x1080").unwrap(), "1920x1080");
        assert_eq!(validate_display_spec("1920x1080/320").unwrap(), "1920x1080/320");
        assert!(validate_display_spec("100x1080").is_err());
        assert!(validate_display_spec("1920x1080/999").is_err());
        assert!(validate_display_spec("1920x1080;rm").is_err());
        assert!(validate_display_spec("bad").is_err());
    }

    #[tokio::test]
    async fn test_execute_action_rejects_screen_share_start_without_peer_ip() {
        let app = Arc::new(crate::app_state::AppState::new(
            Arc::new(crate::identity::DeviceIdentity::new()),
            Arc::new(crate::config::Config::default()),
            std::env::temp_dir(),
            crate::runtime_state::RuntimeState::new(),
            crate::channels::DaemonChannels::new(),
            crate::pairing::TrustedDevices::default(),
            None,
            None,
            None,
        ));
        let res = crate::actions::execute_action(&app, "screen_share_start", &serde_json::Value::Null).await;
        assert!(res.is_err());
        assert!(res.unwrap_err().contains("authenticated peer IP"));
    }

    #[test]
    fn test_parse_systemd_env_filters_allowlisted_keys() {
        let raw = "\
HOME=/home/afnan
WAYLAND_DISPLAY=wayland-1
DISPLAY=:0
NIRI_SOCKET=/run/user/1000/niri.wayland-1.sock
XDG_SESSION_TYPE=wayland
XDG_CURRENT_DESKTOP=niri
XDG_RUNTIME_DIR=/run/user/1000
EMPTY_VAL=
API_SECRET=super=secret
XDF_CURRENT_DESKTOP=COSMIC
";
        let parsed = parse_systemd_env(raw);
        assert_eq!(
            parsed,
            vec![
                ("WAYLAND_DISPLAY".to_string(), "wayland-1".to_string()),
                ("DISPLAY".to_string(), ":0".to_string()),
                ("NIRI_SOCKET".to_string(), "/run/user/1000/niri.wayland-1.sock".to_string()),
                ("XDG_SESSION_TYPE".to_string(), "wayland".to_string()),
                ("XDG_CURRENT_DESKTOP".to_string(), "niri".to_string()),
                ("XDG_RUNTIME_DIR".to_string(), "/run/user/1000".to_string()),
            ]
        );
    }

    #[cfg(unix)]
    #[test]
    fn test_detect_display_sockets_skips_lock_and_finds_sockets() {
        use std::os::unix::net::UnixListener;

        let base = std::env::temp_dir().join(format!("mconnect-disp-test-{}", uuid::Uuid::new_v4()));
        let rt = base.join("rt");
        let x11 = base.join("x11");
        std::fs::create_dir_all(&rt).unwrap();
        std::fs::create_dir_all(&x11).unwrap();

        std::fs::write(rt.join("wayland-1.lock"), b"123").unwrap();
        std::fs::write(x11.join("Xbad"), b"nope").unwrap();
        let _wl = UnixListener::bind(rt.join("wayland-1")).unwrap();
        let _x0 = UnixListener::bind(x11.join("X0")).unwrap();

        let vars = detect_display_sockets(Some(&rt), &x11);
        assert_eq!(
            vars,
            vec![
                ("WAYLAND_DISPLAY".to_string(), "wayland-1".to_string()),
                ("XDG_RUNTIME_DIR".to_string(), rt.display().to_string()),
                ("DISPLAY".to_string(), ":0".to_string()),
            ]
        );

        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn test_select_scrcpy_error_prefers_first_error_line() {
        let cascade = vec![
            "scrcpy 5.1 <https://github.com/Genymobile/scrcpy>".to_string(),
            "ERROR: Could not initialize SDL video: No available video device".to_string(),
            "ERROR: \"adb start-server\" exited unexpectedly".to_string(),
            "ERROR: Could not start adb server".to_string(),
        ];
        assert_eq!(
            select_scrcpy_error(&cascade, Some("exit status: 1")),
            "ERROR: Could not initialize SDL video: No available video device"
        );

        let warn_only = vec![
            "INFO: device connected".to_string(),
            "WARN: Device disconnected".to_string(),
        ];
        assert_eq!(
            select_scrcpy_error(&warn_only, Some("exit status: 1")),
            "WARN: Device disconnected"
        );

        assert_eq!(
            select_scrcpy_error(&[], Some("exit status: 2")),
            "scrcpy exited unexpectedly (exit status: 2)"
        );
    }

    #[test]
    fn test_try_begin_start_prevents_concurrent_double_spawn() {
        let mut ctrl = ScreenShareController::default();
        let first = try_begin_start(&mut ctrl, &serde_json::Value::Null);
        assert!(first.is_ok());
        assert_eq!(ctrl.state.state, "connecting");

        let second = try_begin_start(&mut ctrl, &serde_json::Value::Null);
        assert!(second.is_err());
        assert!(second.unwrap_err().contains("already starting or stopping"));
    }

    #[test]
    fn test_plan_screen_share_stop_gates_adb_disable_on_active_session() {
        assert_eq!(
            plan_screen_share_stop(false, false),
            ScreenShareStopPlan::InactiveNoOp
        );
        assert_eq!(
            plan_screen_share_stop(true, false),
            ScreenShareStopPlan::StopAndDisableAdb
        );
        assert_eq!(
            plan_screen_share_stop(false, true),
            ScreenShareStopPlan::StopAndDisableAdb
        );
        assert_eq!(
            plan_screen_share_stop(true, true),
            ScreenShareStopPlan::StopAndDisableAdb
        );
    }

    #[tokio::test]
    async fn test_stop_and_disable_adb_inactive_stop_leaves_adb_and_clients_untouched() {
        use crate::actions::wireless_adb::WirelessAdbService;
        use crate::channels::StateWatchers;
        use crate::runtime_state::RuntimeState;

        let (tx, mut rx) = tokio::sync::broadcast::channel(8);
        let watchers = StateWatchers::new();
        let adb = WirelessAdbService::new();
        adb.init(tx, watchers.clone()).await;
        let ss = ScreenShareService::new();
        ss.init(watchers, ScreenShareConfig::default()).await;
        let runtime = RuntimeState::new();
        // TEST-NET-3 address so no real adb device could ever match this peer.
        let peer: IpAddr = "203.0.113.250".parse().unwrap();

        assert!(!ss.get_state().await.active);
        let res = ss.stop_and_disable_adb(Some(peer), &adb, &runtime).await;
        assert_eq!(res, Ok("Screen sharing is not active".to_string()));

        assert!(
            rx.try_recv().is_err(),
            "inactive screen_share_stop must not broadcast adb_wireless_set_enabled"
        );
        let snap = runtime.snapshot();
        assert!(!snap.wireless_adb.enabled, "wireless ADB state must not be mutated");
        assert!(!snap.screen_share.active);
    }

    #[cfg(unix)]
    #[test]
    fn test_is_unix_socket_rejects_symlink() {
        use std::os::unix::fs::symlink;
        use std::os::unix::net::UnixListener;

        let base = std::env::temp_dir().join(format!("mconnect-sock-test-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&base).unwrap();
        let real_sock = base.join("real.sock");
        let link_sock = base.join("link.sock");
        let _listener = UnixListener::bind(&real_sock).unwrap();
        symlink(&real_sock, &link_sock).unwrap();

        assert!(is_unix_socket(&real_sock));
        assert!(!is_unix_socket(&link_sock));

        let _ = std::fs::remove_dir_all(&base);
    }
}

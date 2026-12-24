use crate::actions::wireless_adb;
use crate::config::ScreenShareConfig;
use crate::protocol::WireMessage;
use crate::runtime_state;
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::net::IpAddr;
use std::process::Stdio;
use std::sync::{Arc, LazyLock};
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::Command;
use tokio::sync::{broadcast, oneshot, Mutex};
use tracing::{info, warn};

const MAX_SIZE_MIN: u32 = 360;
const MAX_SIZE_MAX: u32 = 4096;
const MAX_FPS_MIN: u32 = 1;
const MAX_FPS_MAX: u32 = 120;
const BITRATE_MBPS_MIN: u32 = 1;
const BITRATE_MBPS_MAX: u32 = 50;
const STOP_GRACE_PERIOD: Duration = Duration::from_secs(2);
const MAX_STDERR_LINES: usize = 6;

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

struct ScreenShareController {
    state: ScreenShareState,
    config: ScreenShareConfig,
    event_tx: Option<broadcast::Sender<WireMessage>>,
    stop_tx: Option<oneshot::Sender<()>>,
    done_rx: Option<oneshot::Receiver<()>>,
}

impl Default for ScreenShareController {
    fn default() -> Self {
        Self {
            state: ScreenShareState::default(),
            config: ScreenShareConfig::default(),
            event_tx: None,
            stop_tx: None,
            done_rx: None,
        }
    }
}

static CONTROLLER: LazyLock<Arc<Mutex<ScreenShareController>>> =
    LazyLock::new(|| Arc::new(Mutex::new(ScreenShareController::default())));

pub async fn init(event_tx: broadcast::Sender<WireMessage>, config: ScreenShareConfig) {
    let mut ctrl = CONTROLLER.lock().await;
    ctrl.event_tx = Some(event_tx);
    ctrl.config = config;
    info!(
        enabled = ctrl.config.enabled,
        max_size = ctrl.config.max_size,
        max_fps = ctrl.config.max_fps,
        bitrate_mbps = ctrl.config.video_bit_rate_mbps,
        "Screen share controller initialized (scrcpy launcher)"
    );
}

async fn publish_state(next: ScreenShareState) {
    let event_tx = {
        let mut ctrl = CONTROLLER.lock().await;
        ctrl.state = next.clone();
        ctrl.event_tx.clone()
    };

    runtime_state::set_screen_share_state(runtime_state::ScreenShareRuntimeInfo {
        active: next.active,
        serial: next.serial.clone(),
        endpoint: next.endpoint.clone(),
        pid: next.pid,
        state: next.state.clone(),
        message: next.message.clone(),
    });

    if let Some(tx) = event_tx {
        let msg = WireMessage {
            msg_type: "event".to_string(),
            id: None,
            payload: Some(json!({
                "event_type": "screen_share_state",
                "data": next,
            })),
        };
        let _ = tx.send(msg);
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

pub async fn get_state() -> ScreenShareState {
    let ctrl = CONTROLLER.lock().await;
    ctrl.state.clone()
}

pub async fn start_for_peer(
    peer_ip: IpAddr,
    params: &serde_json::Value,
    allow_remote_enable: bool,
) -> Result<String, String> {
    let cfg = {
        let ctrl = CONTROLLER.lock().await;
        if !ctrl.config.enabled {
            return Err("Screen sharing is disabled in config.toml ([screen_share].enabled = false)".to_string());
        }
        if ctrl.state.active || matches!(ctrl.state.state.as_str(), "connecting" | "stopping") {
            return Err(match ctrl.state.endpoint.as_deref() {
                Some(ep) => format!("Screen sharing is already active ({ep})"),
                None => "Screen sharing is already starting or stopping".to_string(),
            });
        }
        ctrl.config.clone()
    };

    let opts = ScreenShareOptions::from_config_and_params(&cfg, params)?;

    publish_state(ScreenShareState {
        active: false,
        serial: None,
        endpoint: None,
        pid: None,
        state: "connecting".to_string(),
        message: Some("Preparing wireless ADB connection...".to_string()),
    })
    .await;

    let matched = match wireless_adb::ensure_connected_serial(peer_ip, allow_remote_enable).await {
        Ok(m) => m,
        Err(err) => {
            publish_state(ScreenShareState {
                active: false,
                serial: None,
                endpoint: None,
                pid: None,
                state: "error".to_string(),
                message: Some(err.clone()),
            })
            .await;
            return Err(err);
        }
    };

    let client_name = runtime_state::get_connected_client_name();
    let title = sanitize_window_title(client_name.as_deref());
    let args = build_scrcpy_args(&matched.serial, &title, &opts);

    let mut cmd = Command::new("scrcpy");
    cmd.args(&args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .kill_on_drop(true);

    let mut child = match cmd.spawn() {
        Ok(c) => c,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            let msg = "scrcpy binary not found on host PATH".to_string();
            publish_state(ScreenShareState {
                active: false,
                serial: Some(matched.serial),
                endpoint: Some(matched.endpoint),
                pid: None,
                state: "error".to_string(),
                message: Some(msg.clone()),
            })
            .await;
            return Err(msg);
        }
        Err(e) => {
            let msg = format!("Failed to start scrcpy: {e}");
            publish_state(ScreenShareState {
                active: false,
                serial: Some(matched.serial),
                endpoint: Some(matched.endpoint),
                pid: None,
                state: "error".to_string(),
                message: Some(msg.clone()),
            })
            .await;
            return Err(msg);
        }
    };

    let pid = child.id();
    let stderr_tail = Arc::new(Mutex::new(Vec::<String>::new()));
    if let Some(stderr) = child.stderr.take() {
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
        });
    }

    let (stop_tx, stop_rx) = oneshot::channel::<()>();
    let (done_tx, done_rx) = oneshot::channel::<()>();

    {
        let mut ctrl = CONTROLLER.lock().await;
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

    publish_state(ScreenShareState {
        active: true,
        serial: Some(matched.serial.clone()),
        endpoint: Some(matched.endpoint.clone()),
        pid,
        state: "active".to_string(),
        message: Some(start_msg.clone()),
    })
    .await;

    let watch_serial = matched.serial;
    let watch_endpoint = matched.endpoint;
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

        // Brief yield so stderr reader drains final lines on unexpected exit
        if !stopped_by_user {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }

        let err_snippet = if !stopped_by_user && !exit_status.map(|s| s.success()).unwrap_or(false) {
            let tail = stderr_tail.lock().await;
            if tail.is_empty() {
                exit_status.map(|s| format!("scrcpy exited unexpectedly ({s})"))
            } else {
                Some(tail.last().cloned().unwrap_or_default())
            }
        } else {
            None
        };

        {
            let mut ctrl = CONTROLLER.lock().await;
            ctrl.stop_tx = None;
            ctrl.done_rx = None;
        }

        if let Some(err_msg) = err_snippet {
            warn!(serial = %watch_serial, error = %err_msg, "scrcpy session ended with error");
            publish_state(ScreenShareState {
                active: false,
                serial: None,
                endpoint: Some(watch_endpoint),
                pid: None,
                state: "error".to_string(),
                message: Some(err_msg),
            })
            .await;
        } else {
            info!(serial = %watch_serial, stopped_by_user, "scrcpy session stopped");
            publish_state(ScreenShareState {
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
            })
            .await;
        }

        let _ = done_tx.send(());
    });

    Ok(start_msg)
}

pub async fn stop() -> Result<String, String> {
    let (stop_tx, done_rx) = {
        let mut ctrl = CONTROLLER.lock().await;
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

async fn disable_wireless_adb(peer_ip: Option<IpAddr>, fallback_serial: Option<&str>) -> Option<String> {
    if let Some(ip) = peer_ip {
        return wireless_adb::request_remote_disable(ip).await.ok();
    }
    if let Some(serial) = fallback_serial {
        if let Ok(addr) = serial.parse::<std::net::SocketAddr>() {
            return wireless_adb::request_remote_disable(addr.ip()).await.ok();
        }
    }
    None
}

/// Stops any active `scrcpy` session and disables wireless ADB for `peer_ip`.
pub async fn stop_and_disable_adb(peer_ip: Option<IpAddr>) -> Result<String, String> {
    let (was_active, active_serial) = {
        let ctrl = CONTROLLER.lock().await;
        (ctrl.state.active || ctrl.stop_tx.is_some(), ctrl.state.serial.clone())
    };

    if was_active {
        let _ = stop().await;
    }

    let adb_msg = disable_wireless_adb(peer_ip, active_serial.as_deref()).await;
    match (was_active, adb_msg) {
        (true, Some(_)) => Ok("Screen sharing stopped and wireless debugging disabled".to_string()),
        (true, None) => Ok("Screen sharing stopped".to_string()),
        (false, Some(_)) => Ok("Screen sharing was not active; wireless debugging disabled".to_string()),
        (false, None) => Ok("Screen sharing is not active".to_string()),
    }
}

/// Stops any active `scrcpy` session, sends `adb -s <serial> shell input keyevent 26`,
/// and disables wireless ADB.
pub async fn stop_and_power_off(peer_ip: Option<IpAddr>) -> Result<String, String> {
    let (was_active, active_serial, active_endpoint) = {
        let ctrl = CONTROLLER.lock().await;
        (
            ctrl.state.active || ctrl.stop_tx.is_some(),
            ctrl.state.serial.clone(),
            ctrl.state.endpoint.clone(),
        )
    };

    if was_active {
        let _ = stop().await;
    }

    let (serial, label) = match wireless_adb::resolve_connected_device(peer_ip).await {
        Ok(matched) => (matched.serial, matched.endpoint),
        Err(err) => match active_serial.clone() {
            Some(s) => {
                let lbl = active_endpoint.unwrap_or_else(|| s.clone());
                (s, lbl)
            }
            None => {
                let _ = disable_wireless_adb(peer_ip, active_serial.as_deref()).await;
                return Err(if was_active {
                    format!("Screen sharing stopped and wireless debugging disabled, but failed to turn off screen: {err}")
                } else {
                    err
                });
            }
        },
    };

    let power_res = wireless_adb::send_power_key(&serial).await;
    let _ = disable_wireless_adb(peer_ip, Some(&serial)).await;
    power_res?;

    if was_active {
        Ok(format!("Screen sharing stopped, keyevent 26 sent to {label}, and wireless debugging disabled"))
    } else {
        Ok(format!("Screen sharing was not active; keyevent 26 sent to {label} and wireless debugging disabled"))
    }
}

pub async fn shutdown() {
    let _ = stop().await;
}

#[cfg(test)]
mod tests {
    use super::*;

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
        let res = crate::actions::execute_action("screen_share_start", &serde_json::Value::Null).await;
        assert!(res.is_err());
        assert!(res.unwrap_err().contains("authenticated peer IP"));
    }
}

mod actions;
mod app_state;
mod channels;
mod config;
mod discovery;
mod identity;
mod pairing;
mod protocol;
pub mod runtime_state;
mod server;
pub mod tls;

use clap::{Parser, Subcommand};
use config::Config;
use discovery::DiscoveryAdvertiser;
use identity::DeviceIdentity;
use pairing::{PairingSession, TrustedDevices};
use server::DeckServer;
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::Arc;
use tracing::{error, info, warn};
use tracing_subscriber::{layer::SubscriberExt, util::SubscriberInitExt, EnvFilter};

#[derive(Parser, Debug)]
#[command(
    name = "mconnect",
    author = "Afnan",
    version = env!("CARGO_PKG_VERSION"),
    about = "MConnect Linux Control Daemon — Arch Linux desktop controller",
    long_about = "Lightweight background daemon for MConnect that turns an Android device into a wireless control deck for Arch Linux."
)]
struct Cli {
    /// Path to a custom configuration TOML file
    #[arg(short, long, value_name = "FILE")]
    config: Option<PathBuf>,

    #[command(subcommand)]
    command: Option<Commands>,
}

#[derive(Subcommand, Debug)]
enum Commands {
    /// Inspect the local device identity and active configuration
    Status {
        /// Show raw JSON output
        #[arg(long)]
        json: bool,
    },
    /// Verify configuration syntax and identity validity
    Check,
    /// Generate a one-time QR code in the terminal to pair with the Android app
    Pair {
        /// Override the IP/host endpoint included in the QR code (default: auto-detected or 0.0.0.0)
        #[arg(long)]
        endpoint: Option<String>,
        /// Token validity duration in seconds (default: 60)
        #[arg(long, default_value = "60")]
        timeout: u64,
        /// Show raw JSON output with pairing token and QR data string
        #[arg(long)]
        json: bool,
        /// Optional path to render the QR code directly as a PNG image with 0600 permissions
        #[arg(long)]
        qr_file: Option<PathBuf>,
        /// Interactive approval: approve pending pairing request (optional request ID)
        #[arg(long)]
        approve: Option<Option<String>>,
        /// Interactive approval: deny pending pairing request (optional request ID)
        #[arg(long)]
        deny: Option<Option<String>>,
        /// List currently pending pairing requests
        #[arg(long)]
        list_pending: bool,
        /// Cancel active pairing session and remove temporary pairing artifacts
        #[arg(long)]
        cancel: bool,
    },
    /// List or manage trusted paired devices
    Devices {
        /// Show raw JSON output
        #[arg(long)]
        json: bool,
        /// Revoke a device by its device ID
        #[arg(long)]
        revoke: Option<String>,
    },
    /// Manage Android Wireless Debugging over the authenticated connection
    Adb {
        #[command(subcommand)]
        action: AdbAction,
    },
    /// Launch or control wireless screen sharing via scrcpy
    Screen {
        #[command(subcommand)]
        action: ScreenAction,
    },
    /// Toggle phone mic, mic/VC recording, virtual camera, or audio bridge
    Toggle {
        #[command(subcommand)]
        target: ToggleTarget,
    },
    /// Control bidirectional wireless audio bridge (PC <-> Phone)
    Audio {
        #[command(subcommand)]
        action: AudioBridgeAction,
    },
    /// Internal hook executed by wl-paste --watch to stream clipboard events to the daemon
    #[command(hide = true)]
    ClipHook {
        /// Maximum UTF-8 payload size in bytes forwarded to the daemon
        #[arg(long)]
        max_bytes: Option<usize>,
        /// Maximum image payload size in bytes after compression (lossless up to this limit)
        #[arg(long)]
        max_image_bytes: Option<usize>,
        /// Maximum raw image bytes read before compression
        #[arg(long)]
        max_raw_image_bytes: Option<usize>,
        /// Disable image syncing in the hook
        #[arg(long)]
        no_images: bool,
    },
}

#[derive(Subcommand, Debug)]
enum ToggleTarget {
    /// Toggle phone microphone streaming
    Mic,
    /// Toggle desktop VC / mic recording
    Record,
    /// Toggle phone virtual camera streaming
    Camera,
    /// Toggle wireless audio bridge (PC <-> Phone)
    Audio,
}

#[derive(Subcommand, Debug)]
enum AudioBridgeAction {
    /// Toggle wireless audio bridge on/off
    Toggle,
    /// Stream PC audio to phone
    PcToPhone,
    /// Stream phone audio to PC
    PhoneToPc,
    /// Stop wireless audio bridge
    Stop,
    /// Toggle auto-bridge by headset presence
    Auto,
}

#[derive(Subcommand, Debug)]
enum ScreenAction {
    /// Start wireless screen sharing (connects wireless ADB if needed)
    Start {
        /// Maximum width/height in pixels (0 = native resolution, or 360..=4096)
        #[arg(long)]
        max_size: Option<u32>,
        /// Maximum frames per second (1..=120)
        #[arg(long)]
        max_fps: Option<u32>,
        /// Video bit rate in Mbps (1..=50)
        #[arg(long)]
        bitrate: Option<u32>,
        /// Disable audio forwarding
        #[arg(long)]
        no_audio: bool,
        /// Turn off the phone screen while sharing
        #[arg(long)]
        turn_screen_off: bool,
        /// Keep the phone awake while sharing
        #[arg(long)]
        stay_awake: bool,
        /// View-only mode (disable mouse/keyboard input)
        #[arg(long)]
        view_only: bool,
        /// Create an independent virtual display window via scrcpy --new-display
        #[arg(long)]
        new_display: bool,
        /// Optional virtual display spec (<width>x<height> or <width>x<height>/<dpi>)
        #[arg(long)]
        display_spec: Option<String>,
    },
    /// Stop the active wireless screen-sharing session and disable wireless debugging
    Stop,
    /// Stop screen sharing, send keyevent 223 (sleep), and disable wireless debugging
    Off,
    /// Show wireless screen-sharing status
    Status {
        /// Show raw JSON output
        #[arg(long)]
        json: bool,
    },
}

#[derive(Subcommand, Debug)]
enum AdbAction {
    /// Ask the connected phone to enable Wireless Debugging and connect adb
    Connect,
    /// Disconnect wireless adb and ask the phone to turn off Wireless Debugging
    Disconnect,
    /// Pair once with the 6-digit Wireless Debugging pairing code (auto-discovers port)
    Pair {
        /// 6-digit pairing code shown on the phone (omit to read from stdin/prompt)
        code: Option<String>,
        /// Read the 6-digit pairing code from stdin (keeps it out of process args/history)
        #[arg(long)]
        stdin: bool,
    },
    /// Show wireless adb status
    Status {
        /// Show raw JSON output
        #[arg(long)]
        json: bool,
    },
}

fn init_logging(default_level: &str) {
    let filter = EnvFilter::try_from_default_env()
        .unwrap_or_else(|_| EnvFilter::new(default_level));

    tracing_subscriber::registry()
        .with(filter)
        .with(
            tracing_subscriber::fmt::layer()
                .with_target(false)
                .with_thread_ids(false)
                .with_file(false)
                .with_line_number(false),
        )
        .init();
}

pub(crate) fn get_local_ip() -> Option<std::net::IpAddr> {
    let socket = std::net::UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("8.8.8.8:80").ok()?;
    Some(socket.local_addr().ok()?.ip())
}

async fn send_control_command(cmd: serde_json::Value) -> Result<serde_json::Value, String> {
    use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
    let runtime_dir = crate::runtime_state::resolve_secure_runtime_dir();
    let sock_path = runtime_dir.join("mconnect-control.sock");
    if !sock_path.exists() {
        return Err("MConnect daemon is not running (mconnect-control.sock not found)".to_string());
    }
    let mut stream = tokio::net::UnixStream::connect(&sock_path)
        .await
        .map_err(|e| format!("Failed to connect to control socket {}: {e}", sock_path.display()))?;

    let mut line = serde_json::to_string(&cmd).map_err(|e| e.to_string())?;
    line.push('\n');
    stream.write_all(line.as_bytes()).await.map_err(|e| e.to_string())?;
    stream.flush().await.map_err(|e| e.to_string())?;

    let mut reader = BufReader::new(stream);
    let mut response_line = String::new();
    reader.read_line(&mut response_line).await.map_err(|e| e.to_string())?;

    serde_json::from_str(&response_line).map_err(|e| format!("Invalid daemon response: {e}"))
}

#[tokio::main]
async fn main() -> ExitCode {
    let cli = Cli::parse();

    // Fast-path for clipboard hook (invoked by wl-paste --watch)
    if let Some(Commands::ClipHook {
        max_bytes,
        max_image_bytes,
        max_raw_image_bytes,
        no_images,
    }) = cli.command
    {
        let text_limit = max_bytes.unwrap_or(actions::clipboard::DEFAULT_MAX_CLIPBOARD_BYTES);
        let img_limit =
            max_image_bytes.unwrap_or(actions::clipboard_image::DEFAULT_MAX_IMAGE_BYTES);
        let raw_img_limit =
            max_raw_image_bytes.unwrap_or(actions::clipboard_image::DEFAULT_MAX_RAW_IMAGE_BYTES);
        if let Err(e) = actions::clipboard::send_clip_hook_with_limits(
            text_limit,
            img_limit,
            raw_img_limit,
            !no_images,
        )
        .await
        {
            eprintln!("Clipboard hook error: {e}");
            return ExitCode::FAILURE;
        }
        return ExitCode::SUCCESS;
    }

    // Determine config directory (parent of --config <FILE>, or ~/.config/deck)
    let config_dir = match Config::resolve_config_dir(cli.config.as_deref()) {
        Ok(dir) => dir,
        Err(e) => {
            eprintln!("Error determining configuration directory: {e}");
            return ExitCode::FAILURE;
        }
    };

    // Load or generate configuration
    let (cfg, config_path) = match Config::load_or_create(cli.config.as_deref()) {
        Ok(res) => res,
        Err(e) => {
            eprintln!("Failed to initialize configuration: {e}");
            return ExitCode::FAILURE;
        }
    };

    // Load or generate persistent device identity
    let (ident, identity_path) = match DeviceIdentity::load_or_create(&config_dir) {
        Ok(res) => res,
        Err(e) => {
            eprintln!("Failed to initialize device identity: {e}");
            return ExitCode::FAILURE;
        }
    };

    // Handle CLI subcommands if specified
    if let Some(cmd) = cli.command {
        match cmd {
            Commands::Status { json } => {
                let (trusted, _) = TrustedDevices::load_or_create(&config_dir).unwrap_or_default();
                if json {
                    let out = serde_json::json!({
                        "daemon_id": ident.daemon_id,
                        "hostname": ident.hostname,
                        "friendly_name": cfg.device.resolved_name(),
                        "config_path": config_path,
                        "identity_path": identity_path,
                        "bind_address": cfg.server.bind_address,
                        "port": cfg.server.port,
                        "require_approval": cfg.security.require_approval,
                        "paired_devices_count": trusted.devices.len(),
                    });
                    println!("{}", serde_json::to_string_pretty(&out).unwrap());
                } else {
                    println!("=========================================");
                    println!(" MConnect Linux Daemon (mconnect) Status");
                    println!("=========================================");
                    println!("Daemon ID:       {}", ident.daemon_id);
                    println!("Device Name:     {}", cfg.device.resolved_name());
                    println!("System Host:     {}", ident.hostname);
                    println!("Listen Endpoint: {}:{}", cfg.server.bind_address, cfg.server.port);
                    println!("Paired Devices:  {}", trusted.devices.len());
                    println!("Config Path:     {}", config_path.display());
                    println!("Identity Path:   {}", identity_path.display());
                    println!("Approval Req'd:  {}", cfg.security.require_approval);
                    println!("=========================================");
                }
                return ExitCode::SUCCESS;
            }
            Commands::Check => {
                println!("Configuration check passed: {}", config_path.display());
                println!("Device identity check passed: {}", ident.daemon_id);
                return ExitCode::SUCCESS;
            }
            Commands::Pair {
                endpoint,
                timeout,
                json,
                qr_file,
                approve,
                deny,
                list_pending,
                cancel,
            } => {
                if cancel {
                    match send_control_command(serde_json::json!({ "action": "pair_cancel" })).await {
                        Ok(resp) => {
                            if json {
                                println!("{}", serde_json::json!({ "status": "ok", "removed": resp.get("cleared").cloned().unwrap_or(serde_json::json!([])) }));
                            } else {
                                println!("Pairing cancelled and artifacts cleaned up.");
                            }
                            return ExitCode::SUCCESS;
                        }
                        Err(_) => {
                            let runtime_dir = dirs::runtime_dir().or_else(|| {
                                std::env::var_os("XDG_RUNTIME_DIR")
                                    .filter(|v| !v.is_empty())
                                    .map(PathBuf::from)
                            });
                            match cleanup_pairing_artifacts(&config_dir, runtime_dir.as_deref()) {
                                Ok(removed) => {
                                    if json {
                                        println!("{}", serde_json::json!({ "status": "ok", "removed": removed }));
                                    } else {
                                        println!("Pairing artifacts cleaned up.");
                                    }
                                    return ExitCode::SUCCESS;
                                }
                                Err(e) => {
                                    eprintln!("Failed to cancel pairing: {e}");
                                    return ExitCode::FAILURE;
                                }
                            }
                        }
                    }
                }

                if list_pending {
                    match send_control_command(serde_json::json!({ "action": "list_pending" })).await {
                        Ok(resp) => {
                            if json {
                                println!("{}", serde_json::to_string_pretty(&resp).unwrap());
                            } else {
                                let pending = resp.get("pending").and_then(|p| p.as_array());
                                match pending {
                                    Some(arr) if !arr.is_empty() => {
                                        println!("Pending Pairing Requests ({}):", arr.len());
                                        for p in arr {
                                            println!("  • Request ID: {}", p.get("request_id").and_then(|v| v.as_str()).unwrap_or(""));
                                            println!("    Device:     {}", p.get("device_name").and_then(|v| v.as_str()).unwrap_or(""));
                                            println!("    IP:         {}", p.get("client_ip").and_then(|v| v.as_str()).unwrap_or(""));
                                        }
                                    }
                                    _ => println!("No pending pairing requests."),
                                }
                            }
                            return ExitCode::SUCCESS;
                        }
                        Err(e) => {
                            eprintln!("Error querying daemon: {e}");
                            return ExitCode::FAILURE;
                        }
                    }
                }

                if let Some(req_id_opt) = approve {
                    let cmd = match req_id_opt {
                        Some(id) => serde_json::json!({ "action": "approve", "request_id": id }),
                        None => serde_json::json!({ "action": "approve" }),
                    };
                    match send_control_command(cmd).await {
                        Ok(resp) => {
                            if resp.get("status").and_then(|s| s.as_str()) == Some("ok") {
                                println!("Pairing request approved successfully.");
                                return ExitCode::SUCCESS;
                            } else {
                                eprintln!("Pairing request approval failed: {:?}", resp);
                                return ExitCode::FAILURE;
                            }
                        }
                        Err(e) => {
                            eprintln!("Failed to send approval to daemon: {e}");
                            return ExitCode::FAILURE;
                        }
                    }
                }

                if let Some(req_id_opt) = deny {
                    let cmd = match req_id_opt {
                        Some(id) => serde_json::json!({ "action": "deny", "request_id": id }),
                        None => serde_json::json!({ "action": "deny" }),
                    };
                    match send_control_command(cmd).await {
                        Ok(resp) => {
                            if resp.get("status").and_then(|s| s.as_str()) == Some("ok") {
                                println!("Pairing request denied.");
                                return ExitCode::SUCCESS;
                            } else {
                                eprintln!("Pairing request denial failed: {:?}", resp);
                                return ExitCode::FAILURE;
                            }
                        }
                        Err(e) => {
                            eprintln!("Failed to send denial to daemon: {e}");
                            return ExitCode::FAILURE;
                        }
                    }
                }

                let mut start_cmd = serde_json::json!({
                    "action": "pair_start",
                    "timeout_secs": timeout,
                });
                if let Some(ref ep) = endpoint {
                    start_cmd["endpoint"] = serde_json::json!(ep);
                }

                let start_resp = match send_control_command(start_cmd).await {
                    Ok(resp) if resp.get("status").and_then(|s| s.as_str()) == Some("ok") => resp,
                    Ok(resp) => {
                        let msg = resp.get("message").and_then(|v| v.as_str()).unwrap_or("daemon rejected pair_start");
                        eprintln!("Failed to start pairing session: {msg}");
                        return ExitCode::FAILURE;
                    }
                    Err(e) => {
                        eprintln!("Failed to start pairing via daemon IPC: {e}");
                        eprintln!("Start the daemon first (e.g. `systemctl --user start mconnect.service`).");
                        return ExitCode::FAILURE;
                    }
                };

                let resolved_endpoint = start_resp.get("endpoint").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let cert_fp = start_resp.get("cert_fingerprint_sha256").and_then(|v| v.as_str()).map(|s| s.to_string());
                let pairing_token = start_resp.get("pairing_token").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let expires_at = start_resp.get("expires_at").and_then(|v| v.as_u64()).unwrap_or(0);
                let qr_payload = start_resp.get("qr_payload").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let qr_payload_obj: pairing::QrPairingPayload = match serde_json::from_str(&qr_payload) {
                    Ok(p) => p,
                    Err(e) => {
                        eprintln!("Daemon returned invalid pairing payload: {e}");
                        return ExitCode::FAILURE;
                    }
                };
                let session = PairingSession {
                    payload: qr_payload_obj,
                };

                // If a QR PNG file output was requested, render it directly with 0600 permissions
                if let Some(ref path) = qr_file {
                    if let Err(e) = session.render_png_file(path) {
                        eprintln!("Failed to write QR PNG to {}: {e}", path.display());
                    }
                }

                if json {
                    let out = serde_json::json!({
                        "endpoint": resolved_endpoint,
                        "daemon_id": ident.daemon_id,
                        "device_name": cfg.device.resolved_name(),
                        "cert_fingerprint_sha256": cert_fp,
                        "pairing_token": pairing_token,
                        "qr_payload": qr_payload,
                        "expires_at": expires_at,
                        "qr_file": qr_file.as_ref().map(|p| p.display().to_string()),
                    });
                    println!("{}", serde_json::to_string_pretty(&out).unwrap());
                    return ExitCode::SUCCESS;
                }

                match session.render_terminal_qr() {
                    Ok(qr_art) => {
                        println!("\n=== MConnect One-Time Pairing Code ===");
                        println!("Scan this QR code using the MConnect Android App:\n");
                        println!("{qr_art}");
                        println!("\nDaemon ID:      {}", ident.daemon_id);
                        println!("Device Name:    {}", cfg.device.resolved_name());
                        println!("Endpoint:       {resolved_endpoint}");
                        println!("Pairing Token:  {}", session.payload.pairing_token);
                        println!("Valid For:      {} seconds", timeout);
                        println!("==================================");
                        println!("Waiting for phone to pair (or press Ctrl+C to exit)...");

                        use std::io::Write;
                        use tokio::io::AsyncBufReadExt;

                        let start = std::time::Instant::now();
                        let duration = std::time::Duration::from_secs(timeout);
                        let mut prompted_info: Option<(String, String)> = None; // (request_id, device_id)
                        let mut stdin_lines = tokio::io::BufReader::new(tokio::io::stdin()).lines();
                        let mut stdin_closed = false;
                        let mut ticker = tokio::time::interval(std::time::Duration::from_millis(500));

                        let initial_count = send_control_command(serde_json::json!({ "action": "pair_status" }))
                            .await
                            .ok()
                            .and_then(|r| r.get("paired_devices_count").and_then(|v| v.as_u64()))
                            .unwrap_or(0);

                        while start.elapsed() < duration {
                            tokio::select! {
                                _ = tokio::signal::ctrl_c() => {
                                    println!("\nPairing cancelled by user.");
                                    let _ = send_control_command(serde_json::json!({ "action": "pair_cancel" })).await;
                                    return ExitCode::SUCCESS;
                                }
                                _ = ticker.tick() => {
                                    if let Ok(resp) = send_control_command(serde_json::json!({ "action": "pair_status" })).await {
                                        let active = resp.get("active").and_then(|v| v.as_bool()).unwrap_or(false);
                                        let pending_arr = resp.get("pending").and_then(|p| p.as_array());
                                        if let Some(first) = pending_arr.and_then(|a| a.first()) {
                                            let req_id = first.get("request_id").and_then(|v| v.as_str()).unwrap_or("").to_string();
                                            let dev_id = first.get("device_id").and_then(|v| v.as_str()).unwrap_or("").to_string();
                                            let dev_name = first.get("device_name").and_then(|v| v.as_str()).unwrap_or("Android Device");
                                            let client_ip = first.get("client_ip").and_then(|v| v.as_str()).unwrap_or("");

                                            if prompted_info.as_ref().map(|(r, _)| r) != Some(&req_id) {
                                                prompted_info = Some((req_id.clone(), dev_id));
                                                println!("\n--> Pairing request received from '{}' ({})!", dev_name, client_ip);
                                                print!("    Approve pairing for this device? [Y/n]: ");
                                                let _ = std::io::stdout().flush();
                                            }
                                        }

                                        let has_pending = pending_arr.is_some_and(|a| !a.is_empty());
                                        if !active && !has_pending {
                                            let current_count = resp.get("paired_devices_count").and_then(|v| v.as_u64()).unwrap_or(0);
                                            if current_count > initial_count || (prompted_info.is_none() && !cfg.security.require_approval) {
                                                println!("\nPairing approved! Android device connected successfully.\n");
                                                return ExitCode::SUCCESS;
                                            } else if prompted_info.is_some() {
                                                println!("\nPairing was denied or cancelled.\n");
                                                return ExitCode::SUCCESS;
                                            } else {
                                                println!("\nPairing session ended.\n");
                                                return ExitCode::SUCCESS;
                                            }
                                        }
                                    }
                                }
                                line_res = stdin_lines.next_line(), if !stdin_closed && prompted_info.is_some() => {
                                    match line_res {
                                        Ok(Some(line)) => {
                                            let trimmed = line.trim().to_lowercase();
                                            if let Some((ref req_id, ref _dev_id)) = prompted_info {
                                                let approve = trimmed.is_empty() || trimmed == "y" || trimmed == "yes";
                                                let action = if approve { "approve" } else { "deny" };
                                                let cmd = serde_json::json!({ "action": action, "request_id": req_id });
                                                match send_control_command(cmd).await {
                                                    Ok(resp) => {
                                                        if approve && resp.get("status").and_then(|s| s.as_str()) == Some("ok") {
                                                            println!("\nPairing approved! Android device connected successfully.\n");
                                                            return ExitCode::SUCCESS;
                                                        } else if !approve {
                                                            println!("\nPairing rejected by desktop operator.\n");
                                                            return ExitCode::SUCCESS;
                                                        }
                                                    }
                                                    Err(e) => {
                                                        eprintln!("Failed to send confirmation to daemon: {e}");
                                                    }
                                                }
                                            }
                                        }
                                        _ => {
                                            stdin_closed = true;
                                        }
                                    }
                                }
                            }
                        }

                        println!("\nPairing timed out after {} seconds.", timeout);
                        let _ = send_control_command(serde_json::json!({ "action": "pair_cancel" })).await;
                        return ExitCode::SUCCESS;
                    }
                    Err(e) => {
                        let _ = send_control_command(serde_json::json!({ "action": "pair_cancel" })).await;
                        eprintln!("Failed to generate pairing QR code: {e}");
                        return ExitCode::FAILURE;
                    }
                }
            }
            Commands::Devices { json, revoke } => {
                if let Some(dev_id) = revoke {
                    // Prefer live control IPC so active WebSocket sessions disconnect immediately.
                    let (success, count) = match send_control_command(serde_json::json!({
                        "action": "devices_revoke",
                        "device_id": dev_id,
                    })).await {
                        Ok(resp) if resp.get("status").and_then(|s| s.as_str()) == Some("ok") => (
                            resp.get("success").and_then(|v| v.as_bool()).unwrap_or(false),
                            resp.get("paired_devices_count").and_then(|v| v.as_u64()).unwrap_or(0) as usize,
                        ),
                        Ok(resp) => {
                            let msg = resp.get("message").and_then(|v| v.as_str()).unwrap_or("daemon rejected revoke");
                            eprintln!("Failed to revoke device: {msg}");
                            return ExitCode::FAILURE;
                        }
                        Err(_) => {
                            let (mut trusted, trusted_path) = match TrustedDevices::load_or_create(&config_dir) {
                                Ok(t) => t,
                                Err(e) => {
                                    eprintln!("Failed to load trusted devices: {e}");
                                    return ExitCode::FAILURE;
                                }
                            };
                            let removed = trusted.revoke(&dev_id);
                            if removed {
                                if let Err(e) = trusted.save(&trusted_path) {
                                    eprintln!("Failed to save revoked devices list: {e}");
                                    return ExitCode::FAILURE;
                                }
                            }
                            (removed, trusted.devices.len())
                        }
                    };
                    if json {
                        let out = serde_json::json!({
                            "action": "revoke",
                            "device_id": dev_id,
                            "success": success,
                            "paired_devices_count": count
                        });
                        println!("{}", serde_json::to_string_pretty(&out).unwrap());
                    } else if success {
                        println!("Successfully revoked device: {dev_id}");
                    } else {
                        println!("Device ID '{dev_id}' not found in trusted devices.");
                    }
                    return ExitCode::SUCCESS;
                }

                let devices: Vec<pairing::PairedDevice> = match send_control_command(serde_json::json!({ "action": "devices_list" })).await {
                    Ok(resp) if resp.get("status").and_then(|s| s.as_str()) == Some("ok") => {
                        serde_json::from_value(resp.get("devices").cloned().unwrap_or(serde_json::json!([])))
                            .unwrap_or_default()
                    }
                    _ => match TrustedDevices::load_or_create(&config_dir) {
                        Ok((trusted, _)) => trusted.devices,
                        Err(e) => {
                            eprintln!("Failed to load trusted devices: {e}");
                            return ExitCode::FAILURE;
                        }
                    },
                };

                if json {
                    println!("{}", serde_json::to_string_pretty(&devices).unwrap());
                    return ExitCode::SUCCESS;
                }

                println!("=========================================");
                println!(" MConnect Trusted Paired Devices (Total: {})", devices.len());
                println!("=========================================");
                if devices.is_empty() {
                    println!("No devices paired yet. Run 'mconnect pair' to pair a phone.");
                } else {
                    for (i, dev) in devices.iter().enumerate() {
                        let short_fp = dev
                            .client_cert_fingerprint_sha256
                            .chars()
                            .take(17)
                            .collect::<String>();
                        println!(
                            "{}. Name: {} | ID: {} | Cert: {}... | Paired: {}s ago",
                            i + 1,
                            dev.device_name,
                            dev.device_id,
                            short_fp,
                            std::time::SystemTime::now()
                                .duration_since(std::time::UNIX_EPOCH)
                                .unwrap_or_default()
                                .as_secs()
                                .saturating_sub(dev.paired_at_unix_secs)
                        );
                    }
                }
                println!("=========================================");
                return ExitCode::SUCCESS;
            }
            Commands::Adb { action } => {
                let (ipc_cmd, print_json) = match action {
                    AdbAction::Connect => (serde_json::json!({ "action": "adb_connect" }), false),
                    AdbAction::Disconnect => (serde_json::json!({ "action": "adb_disconnect" }), false),
                    AdbAction::Pair { code, stdin } => {
                        let resolved_code = if let Some(c) = code {
                            c
                        } else {
                            if !stdin {
                                use std::io::Write;
                                print!("Enter 6-digit Wireless Debugging pairing code: ");
                                let _ = std::io::stdout().flush();
                            }
                            let mut line = String::new();
                            if let Err(e) = std::io::stdin().read_line(&mut line) {
                                eprintln!("Failed to read pairing code: {e}");
                                return ExitCode::FAILURE;
                            }
                            line.trim().to_string()
                        };
                        (
                            serde_json::json!({ "action": "adb_pair", "pairing_code": resolved_code }),
                            false,
                        )
                    }
                    AdbAction::Status { json } => (serde_json::json!({ "action": "adb_status" }), json),
                };
                match send_control_command(ipc_cmd).await {
                    Ok(resp) => {
                        let status = resp.get("status").and_then(|s| s.as_str()).unwrap_or("error");
                        if print_json {
                            println!("{}", serde_json::to_string_pretty(&resp).unwrap());
                        } else if let Some(adb_state) = resp.get("wireless_adb") {
                            let state = adb_state.get("state").and_then(|v| v.as_str()).unwrap_or("unknown");
                            let connected = adb_state.get("connected").and_then(|v| v.as_bool()).unwrap_or(false);
                            let endpoint = adb_state.get("endpoint").and_then(|v| v.as_str()).unwrap_or("none");
                            let msg = adb_state.get("message").and_then(|v| v.as_str()).unwrap_or("");
                            println!("Wireless ADB: {state} (connected={connected}, endpoint={endpoint})");
                            if !msg.is_empty() {
                                println!("  {msg}");
                            }
                        } else if let Some(msg) = resp.get("message").and_then(|v| v.as_str()) {
                            if status == "ok" {
                                println!("{msg}");
                            } else {
                                eprintln!("Wireless ADB error: {msg}");
                            }
                        }
                        return if status == "ok" { ExitCode::SUCCESS } else { ExitCode::FAILURE };
                    }
                    Err(e) => {
                        eprintln!("Error querying daemon: {e}");
                        return ExitCode::FAILURE;
                    }
                }
            }
            Commands::Screen { action } => {
                let (ipc_cmd, print_json) = match action {
                    ScreenAction::Start {
                        max_size,
                        max_fps,
                        bitrate,
                        no_audio,
                        turn_screen_off,
                        stay_awake,
                        view_only,
                        new_display,
                        display_spec,
                    } => {
                        let mut params = serde_json::Map::new();
                        if let Some(v) = max_size {
                            params.insert("max_size".to_string(), serde_json::json!(v));
                        }
                        if let Some(v) = max_fps {
                            params.insert("max_fps".to_string(), serde_json::json!(v));
                        }
                        if let Some(v) = bitrate {
                            params.insert("video_bit_rate_mbps".to_string(), serde_json::json!(v));
                        }
                        if no_audio {
                            params.insert("audio".to_string(), serde_json::json!(false));
                        }
                        if turn_screen_off {
                            params.insert("turn_screen_off".to_string(), serde_json::json!(true));
                        }
                        if stay_awake {
                            params.insert("stay_awake".to_string(), serde_json::json!(true));
                        }
                        if view_only {
                            params.insert("view_only".to_string(), serde_json::json!(true));
                        }
                        if new_display || display_spec.is_some() {
                            params.insert("new_display".to_string(), serde_json::json!(true));
                        }
                        if let Some(spec) = display_spec {
                            params.insert("new_display_spec".to_string(), serde_json::json!(spec));
                        }
                        (
                            serde_json::json!({ "action": "screen_start", "params": params }),
                            false,
                        )
                    }
                    ScreenAction::Stop => (serde_json::json!({ "action": "screen_stop" }), false),
                    ScreenAction::Off => (serde_json::json!({ "action": "screen_off" }), false),
                    ScreenAction::Status { json } => (serde_json::json!({ "action": "screen_status" }), json),
                };
                match send_control_command(ipc_cmd).await {
                    Ok(resp) => {
                        let status = resp.get("status").and_then(|s| s.as_str()).unwrap_or("error");
                        if print_json {
                            println!("{}", serde_json::to_string_pretty(&resp).unwrap());
                        } else if let Some(ss) = resp.get("screen_share") {
                            let state = ss.get("state").and_then(|v| v.as_str()).unwrap_or("unknown");
                            let active = ss.get("active").and_then(|v| v.as_bool()).unwrap_or(false);
                            let serial = ss.get("serial").and_then(|v| v.as_str()).unwrap_or("none");
                            let pid = ss
                                .get("pid")
                                .and_then(|v| v.as_u64())
                                .map(|p| p.to_string())
                                .unwrap_or_else(|| "none".to_string());
                            let msg = ss.get("message").and_then(|v| v.as_str()).unwrap_or("");
                            println!("Screen Share: {state} (active={active}, serial={serial}, pid={pid})");
                            if !msg.is_empty() {
                                println!("  {msg}");
                            }
                        } else if let Some(msg) = resp.get("message").and_then(|v| v.as_str()) {
                            if status == "ok" {
                                println!("{msg}");
                            } else {
                                eprintln!("Screen Share error: {msg}");
                            }
                        }
                        return if status == "ok" { ExitCode::SUCCESS } else { ExitCode::FAILURE };
                    }
                    Err(e) => {
                        eprintln!("Error querying daemon: {e}");
                        return ExitCode::FAILURE;
                    }
                }
            }
            Commands::Toggle { target } => {
                let action = match target {
                    ToggleTarget::Mic => "mic_toggle",
                    ToggleTarget::Record => "record_toggle",
                    ToggleTarget::Camera => "camera_toggle",
                    ToggleTarget::Audio => "audio_bridge_toggle",
                };
                match send_control_command(serde_json::json!({ "action": action })).await {
                    Ok(resp) => {
                        let status = resp.get("status").and_then(|s| s.as_str()).unwrap_or("error");
                        if let Some(msg) = resp.get("message").and_then(|v| v.as_str()) {
                            if status == "ok" {
                                println!("{msg}");
                            } else {
                                eprintln!("Toggle error: {msg}");
                            }
                        }
                        return if status == "ok" { ExitCode::SUCCESS } else { ExitCode::FAILURE };
                    }
                    Err(e) => {
                        eprintln!("Error querying daemon: {e}");
                        return ExitCode::FAILURE;
                    }
                }
            }
            Commands::Audio { action } => {
                let req = match action {
                    AudioBridgeAction::Toggle => serde_json::json!({ "action": "audio_bridge_toggle" }),
                    AudioBridgeAction::PcToPhone => serde_json::json!({ "action": "audio_bridge_start", "direction": "pc_to_phone" }),
                    AudioBridgeAction::PhoneToPc => serde_json::json!({ "action": "audio_bridge_start", "direction": "phone_to_pc" }),
                    AudioBridgeAction::Stop => serde_json::json!({ "action": "audio_bridge_stop" }),
                    AudioBridgeAction::Auto => serde_json::json!({ "action": "audio_bridge_auto_toggle" }),
                };
                match send_control_command(req).await {
                    Ok(resp) => {
                        let status = resp.get("status").and_then(|s| s.as_str()).unwrap_or("error");
                        if let Some(msg) = resp.get("message").and_then(|v| v.as_str()) {
                            if status == "ok" {
                                println!("{msg}");
                            } else {
                                eprintln!("Audio bridge error: {msg}");
                            }
                        }
                        return if status == "ok" { ExitCode::SUCCESS } else { ExitCode::FAILURE };
                    }
                    Err(e) => {
                        eprintln!("Error querying daemon: {e}");
                        return ExitCode::FAILURE;
                    }
                }
            }
            Commands::ClipHook { .. } => unreachable!("ClipHook handled in early main fast-path"),
        }
    }

    // Initialize structured logging with config level
    init_logging(&cfg.logging.level);

    let friendly_name = cfg.device.resolved_name();
    let config_arc = Arc::new(cfg);
    let identity_arc = Arc::new(ident);

    info!(
        version = env!("CARGO_PKG_VERSION"),
        daemon_id = %identity_arc.daemon_id,
        friendly_name = %friendly_name,
        bind = format!("{}:{}", config_arc.server.bind_address, config_arc.server.port),
        "Starting MConnect daemon (mconnect)"
    );

    info!(config = %config_path.display(), "Configuration active");
    info!(identity = %identity_path.display(), "Device identity loaded");

    let (trusted_init, _) = TrustedDevices::load_or_create(&config_dir).unwrap_or_default();
    let runtime = runtime_state::RuntimeState::new();
    runtime.init(
        identity_arc.daemon_id.to_string(),
        friendly_name.clone(),
        identity_arc.hostname.clone(),
        config_arc.server.port,
        actions::camera::DEFAULT_CAMERA_PORT,
        trusted_init.devices.len(),
    );

    // Phase 3: Start WebSocket Server
    let server = match DeckServer::bind(
        Arc::clone(&config_arc),
        Arc::clone(&identity_arc),
        config_dir.clone(),
        runtime.clone(),
    ).await {
        Ok(s) => Some(s),
        Err(e) => {
            error!(error = %e, "Failed to start WebSocket server");
            return ExitCode::FAILURE;
        }
    };

    let (server_task, metrics_task, obs_task, notif_task, audio_router_task, audio_bridge_task, audio_bridge_svc, clipboard_task, pw_monitor, screen_share_svc, discord_svc) = match server {
        Some(s) => {
            let app = s.state();
            let event_tx = s.event_sender();
            let state_watch = s.state_watchers();
            let pw_mon = actions::pipewire_monitor::PipeWireMonitor::start();
            app.discord.set_pipewire_monitor(Arc::clone(&pw_mon));
            app.wireless_adb.init(event_tx.clone(), state_watch.clone()).await;
            app.screen_share.init(state_watch.clone(), config_arc.screen_share.clone()).await;
            let n_task = if config_arc.notifications.enabled {
                Some(
                    app.notifications
                        .init(
                            &config_arc.notifications.ignored_packages,
                            &config_arc.notifications.context_rules,
                            config_arc.notifications.timeout_ms,
                            event_tx.clone(),
                            Some(config_path.clone()),
                        )
                        .await,
                )
            } else {
                None
            };
            let obs_t = app.obs.spawn_supervisor(config_arc.obs.clone(), state_watch.clone());
            let m_task = tokio::spawn(actions::metrics::run_metrics_broadcaster(Arc::clone(&app)));
            app.audio_router
                .set_config_persistence(config_path.clone(), config_arc.audio_router.enabled)
                .await;
            app.audio_bridge
                .init(
                    config_path.clone(),
                    &config_arc.audio_bridge,
                    state_watch.clone(),
                    Arc::clone(&pw_mon),
                    app.runtime.clone(),
                )
                .await;
            let ab_svc = Arc::clone(&app.audio_bridge);
            let ab_task = tokio::spawn(Arc::clone(&app.audio_bridge).run_worker(Arc::clone(&pw_mon)));
            let ar_task = tokio::spawn(Arc::clone(&app.audio_router).run_worker(
                state_watch,
                Arc::clone(&pw_mon),
                app.runtime.clone(),
            ));
            let clip_task = if config_arc.clipboard.enabled {
                Some(tokio::spawn(Arc::clone(&app.clipboard).run_supervisor(
                    event_tx,
                    app.runtime.clone(),
                    config_arc.clipboard.max_size_bytes,
                    config_arc.clipboard.sync_images,
                    config_arc.clipboard.max_image_size_bytes,
                    config_arc.clipboard.max_raw_image_size_bytes,
                )))
            } else {
                None
            };
            let ss_svc = Arc::clone(&app.screen_share);
            let discord_svc = Arc::clone(&app.discord);

            let s_task = tokio::spawn(s.run());
            (Some(s_task), Some(m_task), obs_t, n_task, Some(ar_task), Some(ab_task), Some(ab_svc), clip_task, Some(pw_mon), Some(ss_svc), Some(discord_svc))
        }
        None => (None, None, None, None, None, None, None, None, None, None, None),
    };

    // Phase 2: Start mDNS discovery advertisement & UDP discovery responder
    let mdns_advertiser = match DiscoveryAdvertiser::start(
        &friendly_name,
        config_arc.server.port,
        &identity_arc.daemon_id,
    ) {
        Ok(adv) => {
            info!("mDNS discovery active for '_deck._tcp.local.'");
            Some(adv)
        }
        Err(e) => {
            warn!(error = %e, "Could not initialize mDNS advertiser. Discovery will be unavailable");
            None
        }
    };

    let udp_responder_task = tokio::spawn(discovery::run_udp_discovery_responder(
        config_arc.server.bind_address.clone(),
        config_arc.server.port,
        config_arc.server.allow_only_private_network,
        identity_arc.daemon_id,
        friendly_name.clone(),
    ));

    // Wait for termination signals (SIGINT / SIGTERM)
    tokio::select! {
        sig = tokio::signal::ctrl_c() => {
            match sig {
                Ok(()) => info!("Received SIGINT (Ctrl+C), initiating graceful shutdown..."),
                Err(err) => error!(error = %err, "Failed to listen for SIGINT"),
            }
        }
        _ = wait_for_sigterm() => {
            info!("Received SIGTERM, initiating graceful shutdown...");
        }
    }

    // Stop active audio bridge cleanly so virtual speaker sink is unloaded & default restored
    if let Some(ab) = audio_bridge_svc {
        ab.shutdown().await;
    }

    // Stop active scrcpy session cleanly so no orphan window lingers
    if let Some(ss) = screen_share_svc {
        ss.shutdown().await;
    }

    // Stop active Discord capture cleanly before aborting tasks: finalize any
    // recording without syncing to a departing client, stop the phone mic,
    // restore the previous default source, and reap ffmpeg/pacat children.
    if let Some(discord) = discord_svc {
        discord.shutdown(&runtime).await;
    }

    // Abort background tasks on shutdown
    udp_responder_task.abort();
    if let Some(task) = server_task {
        task.abort();
    }
    if let Some(task) = metrics_task {
        task.abort();
    }
    if let Some(task) = obs_task {
        task.abort();
    }
    if let Some(task) = notif_task {
        task.abort();
    }
    if let Some(task) = audio_router_task {
        task.abort();
    }
    if let Some(task) = audio_bridge_task {
        task.abort();
    }
    if let Some(task) = clipboard_task {
        task.abort();
    }
    if let Some(pw) = pw_monitor {
        pw.shutdown();
    }

    // Explicitly stop mDNS advertisement
    if let Some(adv) = mdns_advertiser {
        adv.stop();
    }

    runtime.cleanup();

    info!("Cleaning up resources and terminating mconnect cleanly.");
    ExitCode::SUCCESS
}

#[cfg(unix)]
async fn wait_for_sigterm() {
    use tokio::signal::unix::{signal, SignalKind};
    if let Ok(mut stream) = signal(SignalKind::terminate()) {
        stream.recv().await;
    }
}

#[cfg(not(unix))]
async fn wait_for_sigterm() {
    std::future::pending::<()>().await;
}

fn remove_regular_file_no_symlink(path: &std::path::Path) -> Result<bool, String> {
    let meta = match std::fs::symlink_metadata(path) {
        Ok(m) => m,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(false),
        Err(e) => return Err(format!("Failed to inspect {}: {e}", path.display())),
    };
    if meta.file_type().is_symlink() || !meta.file_type().is_file() {
        return Err(format!("Refusing to remove non-regular or symlinked file: {}", path.display()));
    }
    match std::fs::remove_file(path) {
        Ok(()) => Ok(true),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(false),
        Err(e) => Err(format!("Failed to remove {}: {e}", path.display())),
    }
}

/// Removes `active_pairing.json` from `config_dir` and `mconnect-qr.png` from `runtime_dir` (if provided).
fn cleanup_pairing_artifacts(
    config_dir: &std::path::Path,
    runtime_dir: Option<&std::path::Path>,
) -> Result<Vec<String>, String> {
    let mut removed = Vec::new();
    let pairing_file = config_dir.join(PairingSession::FILE_NAME);
    if remove_regular_file_no_symlink(&pairing_file)? {
        removed.push(PairingSession::FILE_NAME.to_string());
    }
    if let Some(rt) = runtime_dir {
        let qr_file = rt.join("mconnect-qr.png");
        if remove_regular_file_no_symlink(&qr_file)? {
            removed.push("mconnect-qr.png".to_string());
        }
    }
    Ok(removed)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_cleanup_pairing_artifacts_removes_regular_files_and_rejects_symlinks() {
        let root = std::env::temp_dir().join(format!("mconnect-cancel-{}", uuid::Uuid::new_v4()));
        let cfg_dir = root.join("cfg");
        let rt_dir = root.join("rt");
        std::fs::create_dir_all(&cfg_dir).unwrap();
        std::fs::create_dir_all(&rt_dir).unwrap();

        let pairing_file = cfg_dir.join(PairingSession::FILE_NAME);
        let qr_file = rt_dir.join("mconnect-qr.png");
        std::fs::write(&pairing_file, b"{}").unwrap();
        std::fs::write(&qr_file, b"png").unwrap();

        let removed = cleanup_pairing_artifacts(&cfg_dir, Some(&rt_dir)).unwrap();
        assert_eq!(removed.len(), 2);
        assert!(!pairing_file.exists());
        assert!(!qr_file.exists());

        // Idempotent when already absent
        let removed_again = cleanup_pairing_artifacts(&cfg_dir, Some(&rt_dir)).unwrap();
        assert!(removed_again.is_empty());

        #[cfg(unix)]
        {
            let target = root.join("target.txt");
            std::fs::write(&target, b"keep").unwrap();
            std::os::unix::fs::symlink(&target, &qr_file).unwrap();
            let err = cleanup_pairing_artifacts(&cfg_dir, Some(&rt_dir)).unwrap_err();
            assert!(err.contains("symlink"));
            assert!(target.exists(), "symlink target must remain intact");
        }

        let _ = std::fs::remove_dir_all(&root);
    }
}

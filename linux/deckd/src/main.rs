mod config;
mod identity;

use clap::{Parser, Subcommand};
use config::Config;
use identity::DeviceIdentity;
use std::path::PathBuf;
use std::process::ExitCode;
use tracing::{error, info};
use tracing_subscriber::{layer::SubscriberExt, util::SubscriberInitExt, EnvFilter};

#[derive(Parser, Debug)]
#[command(
    name = "deckd",
    author = "Afnan",
    version = env!("CARGO_PKG_VERSION"),
    about = "desx Linux Control Daemon — Arch Linux desktop controller",
    long_about = "Lightweight background daemon for desx that turns an Android device into a wireless control deck for Arch Linux."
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

#[tokio::main]
async fn main() -> ExitCode {
    let cli = Cli::parse();

    // Determine config directory (~/.config/deck)
    let config_dir = match Config::default_config_dir() {
        Ok(dir) => dir,
        Err(e) => {
            eprintln!("Error determining user configuration directory: {e}");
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
                    });
                    println!("{}", serde_json::to_string_pretty(&out).unwrap());
                } else {
                    println!("=========================================");
                    println!(" desx Linux Daemon (deckd) Status");
                    println!("=========================================");
                    println!("Daemon ID:      {}", ident.daemon_id);
                    println!("Device Name:    {}", cfg.device.resolved_name());
                    println!("System Host:    {}", ident.hostname);
                    println!("Listen Endpoint: {}:{}", cfg.server.bind_address, cfg.server.port);
                    println!("Config Path:    {}", config_path.display());
                    println!("Identity Path:  {}", identity_path.display());
                    println!("Approval Req'd: {}", cfg.security.require_approval);
                    println!("=========================================");
                }
                return ExitCode::SUCCESS;
            }
            Commands::Check => {
                println!("Configuration check passed: {}", config_path.display());
                println!("Device identity check passed: {}", ident.daemon_id);
                return ExitCode::SUCCESS;
            }
        }
    }

    // Initialize structured logging with config level
    init_logging(&cfg.logging.level);

    info!(
        version = env!("CARGO_PKG_VERSION"),
        daemon_id = %ident.daemon_id,
        friendly_name = %cfg.device.resolved_name(),
        bind = format!("{}:{}", cfg.server.bind_address, cfg.server.port),
        "Starting desx daemon (deckd)"
    );

    info!(config = %config_path.display(), "Configuration active");
    info!(identity = %identity_path.display(), "Device identity loaded");

    // Phase 1: Wait for termination signals (SIGINT / SIGTERM)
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

    info!("Cleaning up resources and terminating deckd cleanly.");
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

pub mod qr_modal;

use crate::config::Config;
use crate::identity::DeviceIdentity;
use crate::pairing::{PairingSession, TrustedDevices};
use ksni::menu::*;
use ksni::{Category, Status, ToolTip, Tray};
use std::path::PathBuf;
use std::process::Command;
use std::sync::{Arc, Mutex};
use tracing::info;

#[derive(Clone)]
pub struct DeckTray {
    pub config: Arc<Config>,
    pub identity: Arc<DeviceIdentity>,
    pub config_dir: PathBuf,
    pub connected_clients_count: Arc<Mutex<usize>>,
    pub last_connected_device_name: Arc<Mutex<Option<String>>>,
}

impl Tray for DeckTray {
    fn id(&self) -> String {
        "mconnect-deckd".to_string()
    }

    fn title(&self) -> String {
        "MConnect Control Deck".to_string()
    }

    fn category(&self) -> Category {
        Category::Hardware
    }

    fn status(&self) -> Status {
        Status::Active
    }

    fn icon_name(&self) -> String {
        let count = *self.connected_clients_count.lock().unwrap();
        if count > 0 {
            "input-gaming".to_string()
        } else {
            "preferences-desktop-remote-desktop".to_string()
        }
    }

    fn tool_tip(&self) -> ToolTip {
        let count = *self.connected_clients_count.lock().unwrap();
        let last_device = self.last_connected_device_name.lock().unwrap().clone();

        let desc = if count > 0 {
            format!("Connected: {}", last_device.as_deref().unwrap_or("Android Phone"))
        } else {
            format!("Ready ({}:{})", self.config.server.bind_address, self.config.server.port)
        };

        ToolTip {
            title: "MConnect Control Deck".to_string(),
            description: desc,
            icon_name: self.icon_name(),
            icon_pixmap: Vec::new(),
        }
    }

    fn menu(&self) -> Vec<MenuItem<Self>> {
        let count = *self.connected_clients_count.lock().unwrap();
        let last_device = self.last_connected_device_name.lock().unwrap().clone();

        let status_text = if count > 0 {
            format!("🟢 Active: {}", last_device.as_deref().unwrap_or("Phone connected"))
        } else {
            "⚪ MConnect Ready (0 connected)".to_string()
        };

        let (trusted, _) = TrustedDevices::load_or_create(&self.config_dir).unwrap_or_default();

        let config_dir_pair = self.config_dir.clone();
        let config_pair = Arc::clone(&self.config);
        let identity_pair = Arc::clone(&self.identity);

        let endpoint_copy = format!(
            "ws://{}:{}",
            if config_pair.server.bind_address == "0.0.0.0" {
                crate::get_local_ip()
                    .map(|ip| ip.to_string())
                    .unwrap_or_else(|| "127.0.0.1".to_string())
            } else {
                config_pair.server.bind_address.clone()
            },
            config_pair.server.port
        );

        let mut paired_subitems: Vec<MenuItem<Self>> = Vec::new();
        if trusted.devices.is_empty() {
            paired_subitems.push(MenuItem::Standard(StandardItem {
                label: "No devices paired yet".to_string(),
                enabled: false,
                ..Default::default()
            }));
        } else {
            for dev in &trusted.devices {
                let dev_id = dev.device_id.clone();
                let dev_name = dev.device_name.clone();
                let dir = self.config_dir.clone();

                paired_subitems.push(MenuItem::Standard(StandardItem {
                    label: format!("❌ Revoke {}", dev_name),
                    activate: Box::new(move |_| {
                        info!(device = %dev_name, id = %dev_id, "Revoking device from tray");
                        if let Ok((mut t, path)) = TrustedDevices::load_or_create(&dir) {
                            t.revoke(&dev_id);
                            let _ = t.save(&path);
                        }
                    }),
                    ..Default::default()
                }));
            }
        }

        vec![
            // 1. Status header
            MenuItem::Standard(StandardItem {
                label: status_text,
                enabled: false,
                ..Default::default()
            }),
            MenuItem::Separator,

            // 2. Pair New Device (QR)
            MenuItem::Standard(StandardItem {
                label: "📱 Pair New Device (QR Code)".to_string(),
                icon_name: "camera-photo".to_string(),
                activate: Box::new(move |_| {
                    let host = if config_pair.server.bind_address == "0.0.0.0" {
                        crate::get_local_ip()
                            .map(|ip| ip.to_string())
                            .unwrap_or_else(|| "127.0.0.1".to_string())
                    } else {
                        config_pair.server.bind_address.clone()
                    };
                    let resolved_endpoint = format!("{}:{}", host, config_pair.server.port);

                    let session = PairingSession::new(
                        resolved_endpoint,
                        identity_pair.daemon_id,
                        config_pair.device.resolved_name(),
                        60,
                    );

                    qr_modal::spawn_qr_modal(session, config_dir_pair.clone());
                }),
                ..Default::default()
            }),

            // 3. Paired devices submenu
            MenuItem::SubMenu(SubMenu {
                label: format!("📋 Paired Devices ({})", trusted.devices.len()),
                submenu: paired_subitems,
                ..Default::default()
            }),

            // 4. Copy Endpoint
            MenuItem::Standard(StandardItem {
                label: "🔗 Copy WebSocket URL".to_string(),
                activate: Box::new(move |_| {
                    let _ = Command::new("wl-copy")
                        .arg(&endpoint_copy)
                        .spawn();
                    let _ = Command::new("notify-send")
                        .arg("MConnect")
                        .arg(format!("Copied {} to clipboard", endpoint_copy))
                        .spawn();
                }),
                ..Default::default()
            }),

            MenuItem::Separator,

            // 5. Restart daemon
            MenuItem::Standard(StandardItem {
                label: "🔄 Restart Service".to_string(),
                activate: Box::new(|_| {
                    info!("Restarting deckd via systemd");
                    let _ = Command::new("systemctl")
                        .args(["--user", "restart", "deckd"])
                        .spawn();
                }),
                ..Default::default()
            }),

            // 6. Stop daemon
            MenuItem::Standard(StandardItem {
                label: "🛑 Stop Service".to_string(),
                activate: Box::new(|_| {
                    info!("Stopping deckd via systemd");
                    let _ = Command::new("systemctl")
                        .args(["--user", "stop", "deckd"])
                        .spawn();
                }),
                ..Default::default()
            }),
        ]
    }
}

pub async fn start_tray_service(
    config: Arc<Config>,
    identity: Arc<DeviceIdentity>,
    config_dir: PathBuf,
    connected_count: Arc<Mutex<usize>>,
    last_device: Arc<Mutex<Option<String>>>,
) -> Option<ksni::Handle<DeckTray>> {
    use ksni::TrayMethods;

    if std::env::var("WAYLAND_DISPLAY").is_err() && std::env::var("DISPLAY").is_err() {
        info!("No graphical session detected ($WAYLAND_DISPLAY or $DISPLAY unset). Skipping tray applet");
        return None;
    }

    let tray = DeckTray {
        config,
        identity,
        config_dir,
        connected_clients_count: connected_count,
        last_connected_device_name: last_device,
    };

    match tray.spawn().await {
        Ok(handle) => {
            info!("Wayland/X11 system tray applet registered via StatusNotifierItem");
            Some(handle)
        }
        Err(e) => {
            tracing::warn!("Failed to initialize system tray applet: {}", e);
            None
        }
    }
}


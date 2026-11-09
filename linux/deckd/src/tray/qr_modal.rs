use crate::pairing::PairingSession;
use qrcode::QrCode;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::Duration;
use tracing::{info, warn};

pub fn render_qr_png(content: &str, output_path: &Path) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let code = QrCode::new(content.as_bytes())?;
    let image: image::RgbImage = code
        .render::<image::Rgb<u8>>()
        .min_dimensions(320, 320)
        .max_dimensions(480, 480)
        .build();
    image.save(output_path)?;
    Ok(())
}

pub fn spawn_qr_modal(
    session: PairingSession,
    config_dir: PathBuf,
) {
    tokio::spawn(async move {
        let pairing_file = config_dir.join(PairingSession::FILE_NAME);
        if let Ok(data) = serde_json::to_string_pretty(&session) {
            let _ = std::fs::write(&pairing_file, data);
        }

        let qr_payload_str = match serde_json::to_string(&session.payload) {
            Ok(s) => s,
            Err(e) => {
                warn!("Failed to serialize QR payload: {}", e);
                return;
            }
        };

        let temp_dir = std::env::var("XDG_RUNTIME_DIR")
            .map(PathBuf::from)
            .unwrap_or_else(|_| std::env::temp_dir());
        let qr_png_path = temp_dir.join("mconnect-pair-qr.png");

        if let Err(e) = render_qr_png(&qr_payload_str, &qr_png_path) {
            warn!("Failed to render QR PNG: {}", e);
            let _ = std::fs::remove_file(&pairing_file);
            return;
        }

        let endpoint = &session.payload.endpoint;
        let device_name = &session.payload.device_name;

        info!(endpoint = %endpoint, "Opening pairing QR modal dialog");

        let _ = Command::new("notify-send")
            .arg("-i")
            .arg("input-gaming")
            .arg("MConnect Pairing Mode")
            .arg(format!("Scan QR code on screen with MConnect app\nHost: {}\nEndpoint: {}", device_name, endpoint))
            .spawn();

        let child_res = Command::new("feh")
            .arg("--title")
            .arg("MConnect — Pair Device (Scan with Phone)")
            .arg("--geometry")
            .arg("420x420")
            .arg("--auto-zoom")
            .arg("--image-bg")
            .arg("white")
            .arg(&qr_png_path)
            .spawn()
            .or_else(|_| {
                Command::new("zenity")
                    .arg("--info")
                    .arg("--title=MConnect — Pair Device")
                    .arg(format!("--icon={}", qr_png_path.display()))
                    .arg(format!(
                        "--text=Scan this QR code using the MConnect Android App.\n\nHost: {}\nEndpoint: {}\nValid for: 60s",
                        device_name, endpoint
                    ))
                    .spawn()
            })
            .or_else(|_| {
                Command::new("xdg-open")
                    .arg(&qr_png_path)
                    .spawn()
            });

        let mut child = match child_res {
            Ok(c) => c,
            Err(e) => {
                warn!("Could not spawn QR viewer window: {}", e);
                let _ = std::fs::remove_file(&pairing_file);
                let _ = std::fs::remove_file(&qr_png_path);
                return;
            }
        };

        loop {
            tokio::time::sleep(Duration::from_millis(400)).await;

            // 1. Check if user dismissed the modal window
            match child.try_wait() {
                Ok(Some(_)) => {
                    info!("Pairing modal was closed by user");
                    let _ = std::fs::remove_file(&pairing_file);
                    let _ = std::fs::remove_file(&qr_png_path);
                    break;
                }
                Ok(None) => {}
                Err(_) => {
                    break;
                }
            }

            // 2. Check if the daemon consumed and deleted active_pairing.json (pairing approved!)
            if !pairing_file.exists() {
                info!("Pairing confirmed by daemon! Closing modal and sending notification");
                let _ = child.kill();
                let _ = child.wait();
                let _ = std::fs::remove_file(&qr_png_path);

                let _ = Command::new("notify-send")
                    .arg("-i")
                    .arg("input-gaming")
                    .arg("MConnect Control Deck")
                    .arg("Pairing successful! Phone connected.")
                    .spawn();

                break;
            }

            // 3. Check if expired
            if session.is_expired() {
                info!("Pairing session expired");
                let _ = child.kill();
                let _ = child.wait();
                let _ = std::fs::remove_file(&pairing_file);
                let _ = std::fs::remove_file(&qr_png_path);

                let _ = Command::new("notify-send")
                    .arg("-i")
                    .arg("dialog-warning")
                    .arg("MConnect Control Deck")
                    .arg("Pairing request timed out.")
                    .spawn();

                break;
            }
        }
    });
}

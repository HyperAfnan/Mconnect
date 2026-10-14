use qrcode::render::unicode;
use qrcode::QrCode;
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use thiserror::Error;
use uuid::Uuid;

#[derive(Debug, Error)]
pub enum PairingError {
    #[error("I/O error with trusted devices storage: {0}")]
    Io(#[from] std::io::Error),
    #[error("Failed to parse trusted devices: {0}")]
    Parse(#[from] toml::de::Error),
    #[error("Failed to serialize trusted devices: {0}")]
    Serialize(#[from] toml::ser::Error),
    #[error("Failed to generate QR code: {0}")]
    Qr(#[from] qrcode::types::QrError),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct QrPairingPayload {
    pub endpoint: String,
    pub daemon_id: Uuid,
    pub device_name: String,
    pub pairing_token: String,
    pub expires_at: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct PairedDevice {
    pub device_id: String,
    pub device_name: String,
    pub auth_token: String,
    pub paired_at_unix_secs: u64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct TrustedDevices {
    #[serde(default)]
    pub devices: Vec<PairedDevice>,
}

impl TrustedDevices {
    pub const FILE_NAME: &'static str = "trusted_devices.toml";

    pub fn load_or_create(deck_dir: &Path) -> Result<(Self, PathBuf), PairingError> {
        let path = deck_dir.join(Self::FILE_NAME);
        if path.exists() {
            let content = fs::read_to_string(&path)?;
            let trusted: TrustedDevices = toml::from_str(&content)?;
            Ok((trusted, path))
        } else {
            let trusted = TrustedDevices::default();
            let toml_str = toml::to_string_pretty(&trusted)?;
            fs::create_dir_all(deck_dir)?;
            fs::write(&path, toml_str)?;
            Ok((trusted, path))
        }
    }

    pub fn save(&self, path: &Path) -> Result<(), PairingError> {
        let toml_str = toml::to_string_pretty(self)?;
        fs::write(path, toml_str)?;
        Ok(())
    }

    #[allow(dead_code)]
    pub fn is_trusted(&self, device_id: &str, auth_token: &str) -> bool {
        self.devices
            .iter()
            .any(|d| d.device_id == device_id && d.auth_token == auth_token)
    }

    #[allow(dead_code)]
    pub fn add_or_update(&mut self, device: PairedDevice) {
        self.devices.retain(|d| d.device_id != device.device_id);
        self.devices.push(device);
    }

    pub fn revoke(&mut self, device_id: &str) -> bool {
        let initial_len = self.devices.len();
        self.devices.retain(|d| d.device_id != device_id);
        self.devices.len() != initial_len
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairingSession {
    pub payload: QrPairingPayload,
}

impl PairingSession {
    pub const FILE_NAME: &'static str = "active_pairing.json";
    pub fn new(
        endpoint: String,
        daemon_id: Uuid,
        device_name: String,
        validity_secs: u64,
    ) -> Self {
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();

        let pairing_token = format!("{}-{}", Uuid::new_v4().simple(), Uuid::new_v4().simple());

        let payload = QrPairingPayload {
            endpoint,
            daemon_id,
            device_name,
            pairing_token,
            expires_at: now + validity_secs,
        };

        Self { payload }
    }

    #[allow(dead_code)]
    pub fn is_expired(&self) -> bool {
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();
        now > self.payload.expires_at
    }

    pub fn render_terminal_qr(&self) -> Result<String, PairingError> {
        let json_data = serde_json::to_string(&self.payload).unwrap();
        let code = QrCode::new(json_data.as_bytes())?;

        let image = code
            .render::<unicode::Dense1x2>()
            .dark_color(unicode::Dense1x2::Light)
            .light_color(unicode::Dense1x2::Dark)
            .build();

        Ok(image)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_pairing_session_and_qr() {
        let session = PairingSession::new(
            "192.168.1.50:8765".to_string(),
            Uuid::new_v4(),
            "Afnan-Arch".to_string(),
            60,
        );

        assert!(!session.is_expired());
        let qr = session.render_terminal_qr();
        assert!(qr.is_ok());
    }

    #[test]
    fn test_trusted_devices_flow() {
        let mut trusted = TrustedDevices::default();
        let dev = PairedDevice {
            device_id: "phone-123".to_string(),
            device_name: "Pixel 6".to_string(),
            auth_token: "secret-token".to_string(),
            paired_at_unix_secs: 123456,
        };

        trusted.add_or_update(dev);
        assert!(trusted.is_trusted("phone-123", "secret-token"));
        assert!(!trusted.is_trusted("phone-123", "wrong-token"));
        assert!(!trusted.is_trusted("phone-999", "secret-token"));

        assert!(trusted.revoke("phone-123"));
        assert!(!trusted.is_trusted("phone-123", "secret-token"));
    }
}

use qrcode::render::unicode;
use qrcode::QrCode;
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use thiserror::Error;
use uuid::Uuid;

#[cfg(unix)]
use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};

/// Atomically writes a string to disk with restrictive 0600 permissions on Unix systems.
pub fn write_secure_file(path: &Path, content: &str) -> std::io::Result<()> {
    let parent = path
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    let file_name = path
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("mconnect");
    let tmp_path = parent.join(format!(".{file_name}.{}.tmp", Uuid::new_v4().simple()));

    let mut options = std::fs::OpenOptions::new();
    options.write(true).create_new(true);

    #[cfg(unix)]
    options.mode(0o600);

    let write_res = (|| -> std::io::Result<()> {
        let mut file = options.open(&tmp_path)?;
        use std::io::Write;
        file.write_all(content.as_bytes())?;
        file.sync_all()?;

        #[cfg(unix)]
        let _ = std::fs::set_permissions(&tmp_path, std::fs::Permissions::from_mode(0o600));

        std::fs::rename(&tmp_path, path)?;
        Ok(())
    })();

    if write_res.is_err() {
        let _ = std::fs::remove_file(&tmp_path);
    }

    write_res
}

/// Compares two strings in constant time to prevent timing side-channel attacks.
#[inline(never)]
pub fn constant_time_eq(a: &str, b: &str) -> bool {
    let a_bytes = a.as_bytes();
    let b_bytes = b.as_bytes();
    if a_bytes.len() != b_bytes.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a_bytes.iter().zip(b_bytes.iter()) {
        diff |= x ^ y;
    }
    std::hint::black_box(diff) == 0
}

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
    #[serde(default)]
    pub cert_fingerprint_sha256: Option<String>,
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
            #[cfg(unix)]
            let _ = fs::set_permissions(&path, fs::Permissions::from_mode(0o600));

            let content = fs::read_to_string(&path)?;
            let trusted: TrustedDevices = toml::from_str(&content)?;
            Ok((trusted, path))
        } else {
            let trusted = TrustedDevices::default();
            let toml_str = toml::to_string_pretty(&trusted)?;
            fs::create_dir_all(deck_dir)?;
            write_secure_file(&path, &toml_str)?;
            Ok((trusted, path))
        }
    }

    pub fn save(&self, path: &Path) -> Result<(), PairingError> {
        let toml_str = toml::to_string_pretty(self)?;
        write_secure_file(path, &toml_str)?;
        Ok(())
    }

    #[allow(dead_code)]
    pub fn is_trusted(&self, device_id: &str, auth_token: &str) -> bool {
        self.devices
            .iter()
            .any(|d| d.device_id == device_id && constant_time_eq(&d.auth_token, auth_token))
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
        cert_fingerprint_sha256: Option<String>,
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
            cert_fingerprint_sha256,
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

    /// Renders the QR code directly to a PNG file with 0600 permissions.
    pub fn render_png_file(&self, path: &Path) -> Result<(), PairingError> {
        let json_data = serde_json::to_string(&self.payload)
            .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
        let code = QrCode::new(json_data.as_bytes())?;
        let img = code.render::<image::Luma<u8>>()
            .min_dimensions(256, 256)
            .build();

        let mut bytes = Vec::new();
        let encoder = image::codecs::png::PngEncoder::new(&mut bytes);
        use image::ImageEncoder;
        encoder.write_image(
            img.as_raw(),
            img.width(),
            img.height(),
            image::ExtendedColorType::L8,
        ).map_err(|e| std::io::Error::new(std::io::ErrorKind::Other, e))?;

        let mut options = std::fs::OpenOptions::new();
        options.write(true).create(true).truncate(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut file = options.open(path)?;
        use std::io::Write;
        file.write_all(&bytes)?;
        file.flush()?;

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600));
        }

        Ok(())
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
            Some("AA:BB:CC:DD".to_string()),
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

    #[test]
    #[cfg(unix)]
    fn test_trusted_devices_file_permissions_0600() {
        use std::os::unix::fs::PermissionsExt;

        let temp_dir = std::env::temp_dir().join(format!("mconnect-test-perm-{}", Uuid::new_v4()));
        let (trusted, path) = TrustedDevices::load_or_create(&temp_dir).expect("load_or_create failed");

        let meta = fs::metadata(&path).expect("failed to get metadata");
        let mode = meta.permissions().mode() & 0o777;
        assert_eq!(mode, 0o600, "Initial trusted_devices.toml should have 0600 permissions");

        // Now save updated devices
        trusted.save(&path).expect("save failed");
        let meta_saved = fs::metadata(&path).expect("failed to get metadata after save");
        let mode_saved = meta_saved.permissions().mode() & 0o777;
        assert_eq!(mode_saved, 0o600, "Saved trusted_devices.toml should have 0600 permissions");

        let _ = fs::remove_file(&path);
        let _ = fs::remove_dir(&temp_dir);
    }

    #[test]
    fn test_constant_time_eq_correctness() {
        assert!(constant_time_eq("secret123", "secret123"));
        assert!(!constant_time_eq("secret123", "secret124"));
        assert!(!constant_time_eq("secret123", "secret12"));
        assert!(!constant_time_eq("short", "muchlongertokenstring"));
        assert!(constant_time_eq("", ""));
    }

    #[test]
    #[cfg(unix)]
    fn test_render_png_qr_file() {
        use std::os::unix::fs::PermissionsExt;

        let temp_png = std::env::temp_dir().join(format!("test_qr_{}.png", Uuid::new_v4()));
        let session = PairingSession::new(
            "192.168.1.50:8765".to_string(),
            Uuid::new_v4(),
            "Afnan-Arch".to_string(),
            60,
            Some("AA:BB:CC:DD".to_string()),
        );

        let res = session.render_png_file(&temp_png);
        assert!(res.is_ok(), "render_png_file should succeed: {:?}", res.err());
        assert!(temp_png.exists(), "PNG file must exist");

        let meta = fs::metadata(&temp_png).unwrap();
        assert!(meta.len() > 100, "PNG file must not be empty");
        assert_eq!(meta.permissions().mode() & 0o777, 0o600, "PNG file must have 0600 permissions");

        let _ = fs::remove_file(&temp_png);
    }
}

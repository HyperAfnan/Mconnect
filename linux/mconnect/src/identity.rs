use serde::{Deserialize, Serialize};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::SystemTime;
use thiserror::Error;
use tracing::{info, warn};
use uuid::Uuid;

#[cfg(unix)]
use std::os::unix::fs::OpenOptionsExt;

#[derive(Debug, Error)]
pub enum IdentityError {
    #[error("I/O error reading or writing identity: {0}")]
    Io(#[from] std::io::Error),
    #[error("Failed to parse identity JSON: {0}")]
    Parse(#[from] serde_json::Error),
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct DeviceIdentity {
    pub daemon_id: Uuid,
    pub hostname: String,
    pub created_at_unix_secs: u64,
}

impl DeviceIdentity {
    pub const FILE_NAME: &'static str = "identity.json";

    pub fn new() -> Self {
        let daemon_id = Uuid::new_v4();
        let hostname = hostname::get()
            .ok()
            .and_then(|h| h.into_string().ok())
            .unwrap_or_else(|| "unknown-host".to_string());
        let created_at_unix_secs = SystemTime::now()
            .duration_since(SystemTime::UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);

        Self {
            daemon_id,
            hostname,
            created_at_unix_secs,
        }
    }

    pub fn load_or_create(deck_dir: &Path) -> Result<(Self, PathBuf), IdentityError> {
        let identity_file = deck_dir.join(Self::FILE_NAME);

        if identity_file.exists() {
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = fs::set_permissions(&identity_file, fs::Permissions::from_mode(0o600));
            }
            info!(path = %identity_file.display(), "Loading persistent device identity");
            let contents = fs::read_to_string(&identity_file)?;
            let identity: DeviceIdentity = serde_json::from_str(&contents)?;
            Ok((identity, identity_file))
        } else {
            warn!(path = %identity_file.display(), "Device identity not found, generating new UUID");
            fs::create_dir_all(deck_dir)?;

            let identity = Self::new();
            let json = serde_json::to_string_pretty(&identity)?;

            // On Unix, ensure file permissions are restricted (0600)
            let mut options = OpenOptions::new();
            options.write(true).create(true).truncate(true);

            #[cfg(unix)]
            options.mode(0o600);

            let mut file = options.open(&identity_file)?;
            file.write_all(json.as_bytes())?;

            info!(
                daemon_id = %identity.daemon_id,
                hostname = %identity.hostname,
                path = %identity_file.display(),
                "New persistent device identity created"
            );

            Ok((identity, identity_file))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_identity_creation_and_load() {
        let temp_dir = std::env::temp_dir().join(format!("mconnect-test-{}", Uuid::new_v4()));
        let (id1, file_path) = DeviceIdentity::load_or_create(&temp_dir).expect("Create identity");

        assert!(file_path.exists());
        assert_eq!(id1.daemon_id.get_version_num(), 4);

        let (id2, _) = DeviceIdentity::load_or_create(&temp_dir).expect("Load existing identity");
        assert_eq!(id1, id2);

        let _ = fs::remove_dir_all(&temp_dir);
    }
}

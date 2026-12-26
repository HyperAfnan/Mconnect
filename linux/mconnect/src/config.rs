use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use thiserror::Error;
use tracing::{info, warn};

#[derive(Debug, Error)]
pub enum ConfigError {
    #[error("Failed to determine config directory")]
    NoConfigDir,
    #[error("I/O error reading or writing config: {0}")]
    Io(#[from] std::io::Error),
    #[error("Failed to parse TOML configuration: {0}")]
    Parse(#[from] toml::de::Error),
    #[error("Failed to serialize TOML configuration: {0}")]
    Serialize(#[from] toml::ser::Error),
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct Config {
    #[serde(default)]
    pub server: ServerConfig,
    #[serde(default)]
    pub logging: LoggingConfig,
    #[serde(default)]
    pub device: DeviceConfig,
    #[serde(default)]
    pub security: SecurityConfig,
    #[serde(default)]
    pub notifications: NotificationConfig,
    #[serde(default)]
    pub clipboard: ClipboardConfig,
    #[serde(default)]
    pub screen_share: ScreenShareConfig,
    #[serde(default)]
    pub audio_router: AudioRouterConfig,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AudioRouterConfig {
    #[serde(default = "default_audio_router_enabled")]
    pub enabled: bool,
}

fn default_audio_router_enabled() -> bool {
    true
}

impl Default for AudioRouterConfig {
    fn default() -> Self {
        Self {
            enabled: default_audio_router_enabled(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ServerConfig {
    #[serde(default = "default_bind_address")]
    pub bind_address: String,
    #[serde(default = "default_port")]
    pub port: u16,
    #[serde(default = "default_allow_only_private_network")]
    pub allow_only_private_network: bool,
    #[serde(default = "default_tls_enabled")]
    pub tls_enabled: bool,
}

fn default_bind_address() -> String {
    "0.0.0.0".to_string()
}

fn default_port() -> u16 {
    8765
}

fn default_allow_only_private_network() -> bool {
    true
}

fn default_tls_enabled() -> bool {
    true
}

impl Default for ServerConfig {
    fn default() -> Self {
        Self {
            bind_address: default_bind_address(),
            port: default_port(),
            allow_only_private_network: default_allow_only_private_network(),
            tls_enabled: default_tls_enabled(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct LoggingConfig {
    #[serde(default = "default_log_level")]
    pub level: String,
}

fn default_log_level() -> String {
    "info".to_string()
}

impl Default for LoggingConfig {
    fn default() -> Self {
        Self {
            level: default_log_level(),
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct DeviceConfig {
    #[serde(default)]
    pub friendly_name: Option<String>,
}

impl DeviceConfig {
    pub fn resolved_name(&self) -> String {
        self.friendly_name
            .clone()
            .or_else(|| {
                hostname::get()
                    .ok()
                    .and_then(|h| h.into_string().ok())
            })
            .unwrap_or_else(|| "mconnect-linux".to_string())
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SecurityConfig {
    #[serde(default = "default_require_approval")]
    pub require_approval: bool,
    #[serde(default = "default_pairing_timeout_secs")]
    pub pairing_timeout_secs: u64,
}

fn default_require_approval() -> bool {
    true
}

fn default_pairing_timeout_secs() -> u64 {
    60
}

impl Default for SecurityConfig {
    fn default() -> Self {
        Self {
            require_approval: default_require_approval(),
            pairing_timeout_secs: default_pairing_timeout_secs(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ContextRule {
    pub android_package: String,
    pub desktop_app_ids: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NotificationConfig {
    #[serde(default = "default_notifications_enabled")]
    pub enabled: bool,
    #[serde(default)]
    pub ignored_packages: Vec<String>,
    #[serde(default = "default_notification_timeout_ms")]
    pub timeout_ms: i32,
    #[serde(default)]
    pub context_rules: Vec<ContextRule>,
}

fn default_notifications_enabled() -> bool {
    true
}

fn default_notification_timeout_ms() -> i32 {
    7000
}

impl Default for NotificationConfig {
    fn default() -> Self {
        Self {
            enabled: default_notifications_enabled(),
            ignored_packages: vec!["dev.desx".to_string()],
            timeout_ms: default_notification_timeout_ms(),
            context_rules: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ClipboardConfig {
    #[serde(default = "default_clipboard_enabled")]
    pub enabled: bool,
    #[serde(default = "default_clipboard_filter_sensitive")]
    pub filter_sensitive: bool,
    #[serde(default = "default_clipboard_max_size_bytes")]
    pub max_size_bytes: usize,
}

fn default_clipboard_enabled() -> bool {
    true
}

fn default_clipboard_filter_sensitive() -> bool {
    true
}

fn default_clipboard_max_size_bytes() -> usize {
    1_048_576 // 1MB
}

impl Default for ClipboardConfig {
    fn default() -> Self {
        Self {
            enabled: default_clipboard_enabled(),
            filter_sensitive: default_clipboard_filter_sensitive(),
            max_size_bytes: default_clipboard_max_size_bytes(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ScreenShareConfig {
    #[serde(default = "default_screen_share_enabled")]
    pub enabled: bool,
    #[serde(default = "default_screen_share_max_size")]
    pub max_size: u32,
    #[serde(default = "default_screen_share_max_fps")]
    pub max_fps: u32,
    #[serde(default = "default_screen_share_bitrate_mbps")]
    pub video_bit_rate_mbps: u32,
    #[serde(default = "default_screen_share_audio")]
    pub audio: bool,
    #[serde(default = "default_screen_share_stay_awake")]
    pub stay_awake: bool,
    #[serde(default)]
    pub turn_screen_off: bool,
    #[serde(default)]
    pub view_only: bool,
    #[serde(default)]
    pub new_display: bool,
    #[serde(default)]
    pub new_display_spec: Option<String>,
}

fn default_screen_share_enabled() -> bool {
    true
}

fn default_screen_share_max_size() -> u32 {
    1280
}

fn default_screen_share_max_fps() -> u32 {
    60
}

fn default_screen_share_bitrate_mbps() -> u32 {
    8
}

fn default_screen_share_audio() -> bool {
    true
}

fn default_screen_share_stay_awake() -> bool {
    true
}

impl Default for ScreenShareConfig {
    fn default() -> Self {
        Self {
            enabled: default_screen_share_enabled(),
            max_size: default_screen_share_max_size(),
            max_fps: default_screen_share_max_fps(),
            video_bit_rate_mbps: default_screen_share_bitrate_mbps(),
            audio: default_screen_share_audio(),
            stay_awake: default_screen_share_stay_awake(),
            turn_screen_off: false,
            view_only: false,
            new_display: false,
            new_display_spec: None,
        }
    }
}

impl Config {
    pub fn default_config_dir() -> Result<PathBuf, ConfigError> {
        dirs::config_dir()
            .map(|p| p.join("deck"))
            .ok_or(ConfigError::NoConfigDir)
    }

    pub fn default_config_path() -> Result<PathBuf, ConfigError> {
        Ok(Self::default_config_dir()?.join("config.toml"))
    }

    /// Resolves the directory holding config, identity, trusted devices, pairing state, and TLS certs.
    /// Uses the parent directory of `--config <FILE>` when provided, falling back to `~/.config/deck`.
    pub fn resolve_config_dir(custom_path: Option<&Path>) -> Result<PathBuf, ConfigError> {
        match custom_path {
            Some(path) => match path.parent() {
                Some(parent) if !parent.as_os_str().is_empty() => Ok(parent.to_path_buf()),
                _ => Ok(PathBuf::from(".")),
            },
            None => Self::default_config_dir(),
        }
    }

    pub fn load_or_create(custom_path: Option<&Path>) -> Result<(Self, PathBuf), ConfigError> {
        let config_path = match custom_path {
            Some(p) => p.to_path_buf(),
            None => Self::default_config_path()?,
        };

        if config_path.exists() {
            info!(path = %config_path.display(), "Loading existing configuration");
            let contents = fs::read_to_string(&config_path)?;
            let config: Config = toml::from_str(&contents)?;
            Ok((config, config_path))
        } else {
            warn!(path = %config_path.display(), "Configuration file not found, creating default");
            if let Some(parent) = config_path.parent() {
                fs::create_dir_all(parent)?;
            }
            let default_config = Config::default();
            let toml_string = toml::to_string_pretty(&default_config)?;
            fs::write(&config_path, &toml_string)?;
            Ok((default_config, config_path))
        }
    }

    /// Atomically writes this configuration to `path` via a sibling temporary file + rename.
    pub fn save_to(&self, path: &Path) -> Result<(), ConfigError> {
        use std::io::Write;
        if let Some(parent) = path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)?;
            }
        }
        let toml_string = toml::to_string_pretty(self)?;
        let temp_name = format!(
            ".{}.tmp-{}",
            path.file_name().and_then(|n| n.to_str()).unwrap_or("config.toml"),
            uuid::Uuid::new_v4().simple()
        );
        let temp_path = path.with_file_name(temp_name);
        let write_res = fs::OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&temp_path)
            .and_then(|mut f| {
                f.write_all(toml_string.as_bytes())?;
                f.sync_all()
            });
        if let Err(e) = write_res {
            let _ = fs::remove_file(&temp_path);
            return Err(ConfigError::Io(e));
        }
        if let Err(e) = fs::rename(&temp_path, path) {
            let _ = fs::remove_file(&temp_path);
            return Err(ConfigError::Io(e));
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_default_config_serialization() {
        let config = Config::default();
        let serialized = toml::to_string(&config).expect("Serialize default config");
        let deserialized: Config = toml::from_str(&serialized).expect("Deserialize default config");
        assert_eq!(deserialized.server.port, 8765);
        assert_eq!(deserialized.server.bind_address, "0.0.0.0");
        assert_eq!(deserialized.logging.level, "info");
        assert!(deserialized.security.require_approval);
        assert_eq!(deserialized.security.pairing_timeout_secs, 60);
        assert!(deserialized.clipboard.enabled);
        assert_eq!(deserialized.clipboard.max_size_bytes, 1_048_576);
    }

    #[test]
    fn test_resolved_name_fallback() {
        let mut dev = DeviceConfig::default();
        assert!(!dev.resolved_name().is_empty());

        dev.friendly_name = Some("CustomMachine".to_string());
        assert_eq!(dev.resolved_name(), "CustomMachine");
    }

    #[test]
    fn test_resolve_config_dir() {
        let custom = Config::resolve_config_dir(Some(Path::new("/tmp/mconnect-alt/custom.toml"))).unwrap();
        assert_eq!(custom, PathBuf::from("/tmp/mconnect-alt"));

        let bare = Config::resolve_config_dir(Some(Path::new("custom.toml"))).unwrap();
        assert_eq!(bare, PathBuf::from("."));

        let default_dir = Config::resolve_config_dir(None).unwrap();
        assert_eq!(default_dir, Config::default_config_dir().unwrap());
    }

    #[test]
    fn test_notification_context_rules_backward_compat_and_roundtrip() {
        // Config without [notifications] section at all
        let minimal: Config = toml::from_str(
            r#"
[server]
port = 8765
"#,
        )
        .expect("Deserialize minimal config");
        assert!(minimal.notifications.enabled);
        assert!(minimal.notifications.context_rules.is_empty());

        // [notifications] section without context_rules
        let no_rules: Config = toml::from_str(
            r#"
[notifications]
enabled = true
timeout_ms = 5000
"#,
        )
        .expect("Deserialize notifications without context_rules");
        assert_eq!(no_rules.notifications.timeout_ms, 5000);
        assert!(no_rules.notifications.context_rules.is_empty());

        // Full context_rules round-trip
        let with_rules: Config = toml::from_str(
            r#"
[notifications]
enabled = true
ignored_packages = ["dev.desx"]
timeout_ms = 7000

[[notifications.context_rules]]
android_package = "com.whatsapp"
desktop_app_ids = ["zapfast"]
"#,
        )
        .expect("Deserialize config with context_rules");
        assert_eq!(with_rules.notifications.context_rules.len(), 1);
        assert_eq!(
            with_rules.notifications.context_rules[0].android_package,
            "com.whatsapp"
        );
        assert_eq!(
            with_rules.notifications.context_rules[0].desktop_app_ids,
            vec!["zapfast".to_string()]
        );

        let serialized = toml::to_string(&with_rules).expect("Serialize config with rules");
        let roundtrip: Config = toml::from_str(&serialized).expect("Re-deserialize config");
        assert_eq!(
            roundtrip.notifications.context_rules,
            with_rules.notifications.context_rules
        );
    }

    #[test]
    fn test_screen_share_config_backward_compat_and_roundtrip() {
        let minimal: Config = toml::from_str("").expect("Empty config uses screen_share defaults");
        assert!(minimal.screen_share.enabled);
        assert_eq!(minimal.screen_share.max_size, 1280);
        assert_eq!(minimal.screen_share.max_fps, 60);
        assert_eq!(minimal.screen_share.video_bit_rate_mbps, 8);
        assert!(minimal.screen_share.audio);
        assert!(minimal.screen_share.stay_awake);
        assert!(!minimal.screen_share.turn_screen_off);
        assert!(!minimal.screen_share.view_only);

        let custom: Config = toml::from_str(
            r#"
[screen_share]
max_size = 0
max_fps = 30
video_bit_rate_mbps = 12
audio = false
turn_screen_off = true
view_only = true
"#,
        )
        .expect("Custom screen_share config");
        let serialized = toml::to_string(&custom).expect("Serialize custom config");
        let roundtrip: Config = toml::from_str(&serialized).expect("Re-deserialize custom config");
        assert_eq!(roundtrip.screen_share, custom.screen_share);
    }

    #[test]
    fn test_audio_router_config_roundtrip_and_save_to() {
        let minimal: Config = toml::from_str("").expect("Empty config uses audio_router defaults");
        assert!(minimal.audio_router.enabled);

        let root = std::env::temp_dir().join(format!("mconnect-cfg-{}", uuid::Uuid::new_v4()));
        let cfg_path = root.join("config.toml");

        let mut cfg = Config::default();
        cfg.server.port = 9999;
        cfg.audio_router.enabled = false;
        cfg.save_to(&cfg_path).expect("save_to should succeed");

        let (loaded, _) = Config::load_or_create(Some(&cfg_path)).expect("reload should succeed");
        assert_eq!(loaded.server.port, 9999);
        assert!(!loaded.audio_router.enabled);

        let _ = fs::remove_dir_all(&root);
    }
}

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

impl Config {
    pub fn default_config_dir() -> Result<PathBuf, ConfigError> {
        dirs::config_dir()
            .map(|p| p.join("deck"))
            .ok_or(ConfigError::NoConfigDir)
    }

    pub fn default_config_path() -> Result<PathBuf, ConfigError> {
        Ok(Self::default_config_dir()?.join("config.toml"))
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
}

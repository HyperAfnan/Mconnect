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
    #[serde(default)]
    pub audio_bridge: AudioBridgeConfig,
    #[serde(default)]
    pub obs: ObsConfig,
}

#[derive(Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ObsConfig {
    #[serde(default = "default_obs_enabled")]
    pub enabled: bool,
    #[serde(default = "default_obs_websocket_url")]
    pub websocket_url: String,
    #[serde(
        default,
        skip_serializing_if = "Option::is_none",
        alias = "obs_websocket_password"
    )]
    pub websocket_password: Option<String>,
}

impl std::fmt::Debug for ObsConfig {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ObsConfig")
            .field("enabled", &self.enabled)
            .field("websocket_url", &self.websocket_url)
            .field(
                "websocket_password",
                &self.websocket_password.as_ref().map(|_| "<redacted>"),
            )
            .finish()
    }
}

fn default_obs_enabled() -> bool {
    true
}

fn default_obs_websocket_url() -> String {
    "ws://127.0.0.1:4455".to_string()
}

impl Default for ObsConfig {
    fn default() -> Self {
        Self {
            enabled: default_obs_enabled(),
            websocket_url: default_obs_websocket_url(),
            websocket_password: None,
        }
    }
}

impl ObsConfig {
    /// Validates the configured OBS WebSocket URL scheme and authority.
    pub fn validate_url(&self) -> Result<(), String> {
        let trimmed = self.websocket_url.trim();
        let rest = if let Some(r) = trimmed.strip_prefix("ws://") {
            r
        } else if let Some(r) = trimmed.strip_prefix("wss://") {
            r
        } else {
            return Err(format!(
                "Invalid OBS WebSocket URL '{}' (must start with ws:// or wss://)",
                trimmed
            ));
        };
        let authority = rest.split(&['/', '?', '#'][..]).next().unwrap_or("");
        if authority.is_empty() || authority.contains(char::is_whitespace) {
            return Err(format!(
                "Invalid OBS WebSocket URL '{}' (missing or malformed host)",
                trimmed
            ));
        }
        Ok(())
    }

    /// Returns true if a plaintext `ws://` URL targets a non-loopback host.
    pub fn is_non_loopback_plaintext(&self) -> bool {
        let Some(rest) = self.websocket_url.trim().strip_prefix("ws://") else {
            return false;
        };
        let authority = rest.split(&['/', '?', '#'][..]).next().unwrap_or("");
        let host = if let Some(bracketed) = authority.strip_prefix('[') {
            bracketed.split(']').next().unwrap_or("")
        } else {
            authority.split(':').next().unwrap_or("")
        };
        !matches!(host, "127.0.0.1" | "::1" | "localhost")
    }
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
pub struct AudioBridgeConfig {
    #[serde(default = "default_audio_bridge_enabled")]
    pub enabled: bool,
    #[serde(default = "default_audio_bridge_mute_pc_speakers")]
    pub mute_pc_speakers: bool,
    #[serde(default = "default_audio_bridge_bitrate_kbps")]
    pub bitrate_kbps: u32,
}

fn default_audio_bridge_enabled() -> bool {
    true
}

fn default_audio_bridge_mute_pc_speakers() -> bool {
    true
}

fn default_audio_bridge_bitrate_kbps() -> u32 {
    96
}

impl Default for AudioBridgeConfig {
    fn default() -> Self {
        Self {
            enabled: default_audio_bridge_enabled(),
            mute_pc_speakers: default_audio_bridge_mute_pc_speakers(),
            bitrate_kbps: default_audio_bridge_bitrate_kbps(),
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
    #[serde(default = "default_clipboard_sync_images")]
    pub sync_images: bool,
    #[serde(default = "default_clipboard_max_image_size_bytes")]
    pub max_image_size_bytes: usize,
    #[serde(default = "default_clipboard_max_raw_image_size_bytes")]
    pub max_raw_image_size_bytes: usize,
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

fn default_clipboard_sync_images() -> bool {
    true
}

fn default_clipboard_max_image_size_bytes() -> usize {
    10 * 1024 * 1024 // 10 MiB lossless threshold & wire cap
}

fn default_clipboard_max_raw_image_size_bytes() -> usize {
    50 * 1024 * 1024 // 50 MiB outer raw safety cap before compression
}

impl Default for ClipboardConfig {
    fn default() -> Self {
        Self {
            enabled: default_clipboard_enabled(),
            filter_sensitive: default_clipboard_filter_sensitive(),
            max_size_bytes: default_clipboard_max_size_bytes(),
            sync_images: default_clipboard_sync_images(),
            max_image_size_bytes: default_clipboard_max_image_size_bytes(),
            max_raw_image_size_bytes: default_clipboard_max_raw_image_size_bytes(),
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
        let mut opts = fs::OpenOptions::new();
        opts.write(true).create_new(true);
        #[cfg(unix)]
        if self.obs.websocket_password.is_some() {
            use std::os::unix::fs::OpenOptionsExt;
            opts.mode(0o600);
        }
        let write_res = opts.open(&temp_path).and_then(|mut f| {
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

    /// Serializes a load-modify-write update to `path` so concurrent subsystems
    /// (e.g., `audio_router` and `notifications`) never overwrite each other's changes.
    pub fn update_file<F>(path: &Path, mutate: F) -> Result<(), ConfigError>
    where
        F: FnOnce(&mut Config),
    {
        static CONFIG_SAVE_LOCK: std::sync::LazyLock<std::sync::Mutex<()>> =
            std::sync::LazyLock::new(|| std::sync::Mutex::new(()));

        let _guard = CONFIG_SAVE_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let (mut cfg, resolved_path) = Self::load_or_create(Some(path))?;
        mutate(&mut cfg);
        cfg.save_to(&resolved_path)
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

    #[test]
    fn test_obs_config_backward_compat_alias_and_debug_redaction() {
        let minimal: Config = toml::from_str("").expect("Empty config uses obs defaults");
        assert!(minimal.obs.enabled);
        assert_eq!(minimal.obs.websocket_url, "ws://127.0.0.1:4455");
        assert!(minimal.obs.websocket_password.is_none());

        // Serialized default omits websocket_password
        let default_toml = toml::to_string(&minimal).expect("Serialize default config");
        assert!(!default_toml.contains("websocket_password"));

        // Alias `obs_websocket_password` works
        let with_alias: Config = toml::from_str(
            r#"
[obs]
enabled = true
websocket_url = "ws://127.0.0.1:4455"
obs_websocket_password = "super-secret-value"
"#,
        )
        .expect("Deserialize obs alias");
        assert_eq!(
            with_alias.obs.websocket_password.as_deref(),
            Some("super-secret-value")
        );

        // Debug redacts password
        let dbg = format!("{:?}", with_alias.obs);
        assert!(!dbg.contains("super-secret-value"));
        assert!(dbg.contains("<redacted>"));

        // Round-trip via save_to enforces 0600 on Unix when password is set
        let root = std::env::temp_dir().join(format!("mconnect-obs-cfg-{}", uuid::Uuid::new_v4()));
        let cfg_path = root.join("config.toml");
        with_alias.save_to(&cfg_path).expect("save_to should succeed");
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(&cfg_path).unwrap().permissions().mode() & 0o777;
            assert_eq!(mode, 0o600);
        }
        let (loaded, _) = Config::load_or_create(Some(&cfg_path)).expect("reload should succeed");
        assert_eq!(loaded.obs, with_alias.obs);

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn test_obs_config_url_validation() {
        assert!(ObsConfig::default().validate_url().is_ok());
        assert!(!ObsConfig::default().is_non_loopback_plaintext());

        let wss = ObsConfig {
            websocket_url: "wss://obs.example.com:4455".to_string(),
            ..Default::default()
        };
        assert!(wss.validate_url().is_ok());
        assert!(!wss.is_non_loopback_plaintext());

        let lan_ws = ObsConfig {
            websocket_url: "ws://192.168.1.50:4455".to_string(),
            ..Default::default()
        };
        assert!(lan_ws.validate_url().is_ok());
        assert!(lan_ws.is_non_loopback_plaintext());

        let ipv6_loopback = ObsConfig {
            websocket_url: "ws://[::1]:4455".to_string(),
            ..Default::default()
        };
        assert!(ipv6_loopback.validate_url().is_ok());
        assert!(!ipv6_loopback.is_non_loopback_plaintext());

        for bad in ["http://127.0.0.1:4455", "ws://", "ws:///path", "not-a-url"] {
            let cfg = ObsConfig {
                websocket_url: bad.to_string(),
                ..Default::default()
            };
            assert!(cfg.validate_url().is_err(), "expected error for {bad}");
        }
    }

    #[test]
    fn test_config_update_file_preserves_other_sections() {
        let root = std::env::temp_dir().join(format!("mconnect-upd-cfg-{}", uuid::Uuid::new_v4()));
        let cfg_path = root.join("config.toml");

        let mut initial = Config::default();
        initial.server.port = 9123;
        initial.audio_router.enabled = false;
        initial.obs.websocket_password = Some("secret-pw".to_string());
        initial.save_to(&cfg_path).expect("initial save");

        Config::update_file(&cfg_path, |cfg| {
            cfg.notifications.ignored_packages.push("com.example.muted".to_string());
        })
        .expect("update_file should succeed");

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = fs::metadata(&cfg_path).unwrap().permissions().mode() & 0o777;
            assert_eq!(mode, 0o600);
        }

        let (loaded, _) = Config::load_or_create(Some(&cfg_path)).expect("reload");
        assert_eq!(loaded.server.port, 9123);
        assert!(!loaded.audio_router.enabled);
        assert_eq!(loaded.obs.websocket_password.as_deref(), Some("secret-pw"));
        assert!(loaded
            .notifications
            .ignored_packages
            .contains(&"com.example.muted".to_string()));

        let _ = fs::remove_dir_all(&root);
    }
}

# Android Application (`android/`)

| | |
|---|---|
| **Audience** | Android developers, contributors, UI/UX designers |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep (`MainActivity.kt` + `ui/*.kt`), 2026-12-28 (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 26`, `versionName = 1.0.0`) |
| **Source of truth** | `android/app/src/main/java/dev/desx/`, `android/app/src/main/AndroidManifest.xml`, `android/app/build.gradle.kts` |

The MConnect Android application is built with Kotlin and Jetpack Compose using Material 3 (M3). Its v2 UI organizes
discovery, quick controls, clipboard sync, inline High RAM task management, and grouped settings across a single-activity
drawer-based layout alongside home-screen and Quick Settings tile surfaces.

---

## 1. Package & Architecture Map

```mermaid
flowchart TD
    subgraph AppRoot["Application Root"]
        App["DesxApp : Application"]
        Session["DeckSession (Singleton)"]
        Activity["MainActivity (Single Activity + ModalNavigationDrawer)"]
    end

    subgraph ServiceLayer["Services, Tiles & Receivers"]
        FGS["DeckService (connectedDevice|microphone|camera|mediaProjection)"]
        NotifListener["DeckNotificationListenerService"]
        Boot["BootReceiver"]
        Worker["ReconnectWorker + UpdateCheckWorker (WorkManager)"]
        Widget["DeckActionsWidgetProvider + WidgetActionReceiver"]
        Tiles["7 Quick Settings TileServices"]
    end

    subgraph CoreManagers["Core Managers"]
        Conn["DeckConnectionManager (OkHttp WSS + mTLS)"]
        Tls["TlsPinningTrustManager + ClientKeyManager"]
        Auto["AutoConnectCoordinator"]
        Pairing["PairingManager (DataStore + Tink AEAD)"]
        Updater["UpdateManager + GitHubUpdateApi + ApkDownloader"]
        Discovery["DeckDiscoveryService + NetworkConnectivityMonitor"]
        Audio["PhoneMicStreamer + OpusEncoderWrapper + OggOpusStitcher + AudioBridge"]
        Camera["PhoneCameraStreamer + CameraStreamClient"]
        Clip["ClipboardSyncManager"]
        Adb["WirelessAdbManager + ScreenSharePrefs"]
        Layout["DeckLayoutManager (legacy model)"]
    end

    subgraph UILayer["Jetpack Compose UI (v2 Material 3)"]
        Chrome["MConnectTopBar + MConnectDrawerContent + SettingsWidgets"]
        Home["HomeScreen (Saved + Nearby Devices)"]
        Control["ControlScreen (5x2 Tiles + Clipboard + High RAM Tasks)"]
        Scan["PairingScreen (QR Scanner + Manual JSON)"]
        Settings["SettingsScreen + AppNotificationsScreen"]
        Sub["AboutScreen + UpdatesScreen + RequestFeatureScreen*"]
    end

    App --> Session
    Session --> Conn
    Session --> Auto
    Session --> Pairing
    Session --> Updater
    Session --> Layout
    Session --> Discovery
    Session --> Audio
    Session --> Clip
    Session --> Adb
    Session --> FGS
    Conn --> Tls
    Conn --> Camera
    Boot --> Worker
    Worker --> Updater
    Widget --> FGS
    Tiles --> FGS
    Activity --> Chrome
    Chrome --> Home
    Chrome --> Control
    Chrome --> Scan
    Chrome --> Settings
    Settings --> Sub
```

<sub>*`RequestFeatureScreen` is currently a local UI placeholder.</sub>

### Module Responsibilities

| Package | Key Classes | Responsibility |
|---|---|---|
| `dev.desx` | `MainActivity`, `DesxApp`, `AppScreen` | Process lifecycle anchor, permission launchers, `ModalNavigationDrawer`, and `AppScreen` navigation host. |
| `dev.desx.session` | `DeckSession` | Application-scoped coordinator owning connection, pairing, discovery, clipboard, ADB, audio, theme, and update managers. |
| `dev.desx.service` | `DeckService`, `BootReceiver`, `ReconnectWorker`, `UpdateCheckWorker` | Foreground service anchor (`connectedDevice\|microphone\|camera\|mediaProjection`, wake lock, ongoing notification), boot/update receiver, WorkManager reconnect scheduling, and daily GitHub release check. |
| `dev.desx.update` | `UpdateManager`, `UpdatePolicy`, `UpdateVersion`, `UpdatePreferences`, `GitHubUpdateApi`, `ApkDownloader`, `UpdateNotifier`, `UpdateInstaller`, `UpdateModels` | GitHub Releases update check (startup/daily/manual), SemVer selection, notification channel `desx_updates`, SHA-256 verified APK download, and foreground install handoff. |
| `dev.desx.notifications` | `DeckNotificationListenerService`, `NotificationFilterManager` | Notification listener service (mirroring/dismissals) and per-package filter preferences. |
| `dev.desx.connection` | `DeckConnectionManager`, `ConnectionMessageRouter`, `RecordingChunkSync`, `AutoConnectCoordinator`, `TlsPinningTrustManager`, `ClientKeyManager` | OkHttp WSS client with mandatory mTLS, command correlation (10 s timeout), auto-reconnect coordination, and SHA-256 certificate pinning. |
| `dev.desx.discovery` | `DeckDiscoveryService`, `NetworkConnectivityMonitor` | mDNS (`NsdManager`) + UDP broadcast discovery with `MulticastLock`, plus network-change callbacks. |
| `dev.desx.pairing` | `PairingManager`, `TinkAeadManager`, `EncryptedPairingSerializer`, `QrPayload` | Jetpack DataStore + Tink AEAD (`AES256_GCM`) storage for paired decks and pinned fingerprints. |
| `dev.desx.audio` | `PhoneMicStreamer`, `HeadsetMonitor`, `PcAudioPlayer`, `PhonePlaybackStreamer`, `OpusEncoderWrapper`, `OggOpusStitcher`, `PhoneMicTileService`, `AudioBridgeTileService`, `MicRecordTileService` | Real-time 48 kHz Opus phone mic, bidirectional wireless audio bridge (`PC ↔ Phone`), lossless Ogg stitching, and Quick Settings tiles. |
| `dev.desx.camera` | `PhoneCameraStreamer`, `CameraStreamClient`, `VirtualCameraTileService` | CameraX + H.264 `MediaCodec` encoder (`1920x1080` @ `30fps`), TLS TCP stream client (`:8766`), and Quick Settings tile. |
| `dev.desx.clipboard` | `ClipboardSyncManager`, `ClipboardTileService` | Bidirectional clipboard sync (UTF-8 & JSON-escaped 1 MiB guard) and Quick Settings tile. |
| `dev.desx.adb` | `WirelessAdbManager`, `TempDevModeController`, `TempDevModeFeatures`, `WirelessAdbTileService` | Wireless Debugging toggle (`WRITE_SECURE_SETTINGS`), Developer Options launcher, temporary developer mode + feature-scoped confirm/restore bookkeeping, and Quick Settings tile. |
| `dev.desx.screen` | `ScreenSharePrefs`, `ScreenShareTileService` | Persisted `scrcpy` options and Quick Settings tile for wireless screen sharing. |
| `dev.desx.widget` | `DeckActionsWidgetProvider`, `WidgetActionReceiver` | Exported home-screen widget provider paired with unexported (`exported="false"`) action receiver for `TOGGLE_*` intents. |
| `dev.desx.model` | `WireMessage`, `DeckTile`, `DiscoveredDeck`, `Protocol.kt` | Wire protocol v2 models, endpoint validation, and tile definitions. |
| `dev.desx.ui.theme` | `Color.kt`, `ColorPreset.kt`, `Theme.kt`, `ThemePrefs.kt`, `ExtendedColors.kt`, `Type.kt` | Material 3 dark palettes with Lavender/Ocean/Forest presets, persisted theme prefs and Material You wallpaper colors (Android 12+), semantic tokens (`success`, `warning`, `info`), and typography. |
| `dev.desx.ui` | `HomeScreen`, `ControlScreen`, `PairingScreen`, `SettingsScreen`, `AppNotificationsScreen`, `AboutScreen`, `UpdatesScreen`, `RequestFeatureScreen`, `CameraBlackoutOverlay`, `V2Formatters` | Active v2 Compose screens, OLED camera blackout overlay, and pure formatting/filtering helpers. |
| `dev.desx.ui.components` | `MConnectTopBar`, `MConnectDrawerContent`, `SettingsWidgets` | Shared `72.dp` top bar (`ScanQr`, `LinkOff` disconnect, `Back`), `300.dp` navigation drawer, and reusable settings list controls. |
| `dev.desx.ui.notifications` | `InstalledAppsLoader` | Async IO helper loading installed/system apps for `AppNotificationsScreen`. |
| `dev.desx.ui.cards` / `sheets` / `macro` / `audio` | Legacy v1 composables (`DeckScreen`, `DiscoveryScreen`, `ObsStudioCard`, `DiscordVcCard`, `SystemMetricsSheet`, `NotificationFilterSheet`, etc.) | Retained unused in the repository after the v2 UI cutover. |

---

## 2. v2 Material 3 Design System & Navigation

1. **Dark Material 3 Theme (`ColorPreset` + `ThemePrefs`):** the app is dark-only. `ColorPreset` defines curated dark
   schemes — `Lavender` (default: `#D0BCFF` primary, `#141218` bg, `#1D1B20` / `#211F26` / `#2B2930` surface containers),
   `Ocean` (`#8AD0EC` primary), and `Forest` (`#9CD49F` primary) — sharing neutral surface, outline, and error tokens.
   `ThemePrefs` persists the selected preset and the **Use wallpaper colors** toggle (`desx_theme_prefs`); the toggle applies
   Material You (`dynamicDarkColorScheme`) on Android 12+ and is disabled on older versions. Picking a preset turns wallpaper
   colors off.
2. **Semantic Color Tokens (`ExtendedColorScheme`):** Composition local providing `success`, `warning`, and `info` roles
   with paired container/content colors (used for the `ControlScreen` Audio Bridge permission banner and blackout/status cues).
3. **Navigation Model (`AppScreen`):**
   - Root screens: `HOME` (saved & nearby devices) and `CONTROL` (conditional Audio Bridge `mediaProjection` banner, 5×2 quick tile grid, latest clipboard card, inline High RAM tasks card + `ConfirmEndTaskDialog`).
   - Drawer destinations (`MConnectDrawerContent`): `SCAN` (QR pairing + manual JSON fallback), `REQUEST_FEATURE` (placeholder), and `SETTINGS` (top bar has no `Back` button; system back returns to `previousRoot`).
   - Settings sub-screens (preserving `settingsListState` scroll position): `APP_NOTIFICATIONS`, `UPDATES` (in-app updater state, toggles, changelog, and install actions), and `ABOUT` (reuses the app logo `app_logo.png`, dynamic version/ABI, GitHub links).
4. **Canonical v2 Components:** `ModalNavigationDrawer`, `MConnectTopBar`, `LazyColumn`, custom `52×32` switch pills, choice chips, smooth sliders (`steps = 0`), rounded `24.dp` / `20.dp` cards, and `28.dp`↔`18.dp` animated quick tiles.

---

## 3. Foreground Service & Lifecycle Management

To keep background WebSocket, audio, and camera sessions alive across screen lock and Doze mode:

- **Service Declaration (`AndroidManifest.xml`):**
  ```xml
  <service
      android:name=".service.DeckService"
      android:exported="false"
      android:stopWithTask="false"
      android:foregroundServiceType="connectedDevice|microphone|camera" />
  ```
- **Process Persistence:** Long-lived state lives in `DesxApp.session`, not `MainActivity`, so rotation or leaving the
  activity does not drop the socket, microphone, or camera.
- **Wake Lock Protection:** `DeckService` acquires a `PARTIAL_WAKE_LOCK` (`desx:deck`) while connected and releases it
  on disconnect.
- **Dynamic Type Promotion:** `DeckService` starts with `FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE` and bitwise-ORs
  `FOREGROUND_SERVICE_TYPE_MICROPHONE` and/or `FOREGROUND_SERVICE_TYPE_CAMERA` when those streams are active (falling
  back gracefully to `CONNECTED_DEVICE` if the platform rejects promotion).
- **Resilience Components:** `BootReceiver` handles `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`; `ReconnectWorker` uses
  WorkManager to restore connectivity after background kills or network transitions.
- **Security Flags:** `allowBackup="false"`, `fullBackupContent="false"`, and `usesCleartextTraffic="false"`.

---

## 4. Audio Pipeline & Ogg Stitching

```mermaid
sequenceDiagram
    participant Mic as AudioRecord (48kHz Mono)
    participant DSP as NoiseSuppressor / AcousticEchoCanceler
    participant Enc as OpusEncoderWrapper (20ms frames)
    participant WS as WSS WebSocket (:8765)
    participant Daemon as mconnect Server
    participant Storage as MediaStore / OggOpusStitcher

    Mic->>DSP: Raw PCM Audio
    DSP->>Enc: Processed PCM
    Enc->>WS: Binary Frame (0x01 Opus Prefix)
    WS->>Daemon: Stream Ingest
    Note over Daemon: Discord VC / Mic Recording Active
    Daemon-->>WS: Segment Chunks (Base64)
    WS-->>Storage: Validate session_id & cache chunk
    Note over Storage: Recording Stopped
    Storage->>Storage: OggOpusStitcher concatenates segments into .opus file
    Storage->>Storage: Insert into MediaStore (DIRECTORY_RECORDINGS)
```

- Binary audio frames begin with `0x01` followed by the Opus payload (daemon rejects binary frames > `4 KiB`).
- Incoming recording chunk session IDs are validated against `^vc_[0-9]{1,20}$` before saving (`DeckConnectionManager`).
- `OggOpusStitcher` concatenates Ogg Opus segments losslessly into `MediaStore` under `Environment.DIRECTORY_RECORDINGS`.

---

## 5. Permissions Matrix

| Permission | Rationale | Requested / Granted |
|---|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | TLS WebSocket, camera TCP stream, and connectivity checks | Install |
| `CHANGE_WIFI_MULTICAST_STATE` | Receiving mDNS broadcast packets | Install |
| `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED` | Keep connection alive and schedule reconnect on boot/update | Install |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_CAMERA` | Background WebSocket, mic streaming, and virtual camera streaming | Install |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Prompt user to exempt app from aggressive Doze kills | User prompt in app |
| `CAMERA` | QR code scanning and Virtual Camera streaming | Runtime (camera feature) |
| `RECORD_AUDIO` | Phone microphone streaming | Runtime (mic feature) |
| `POST_NOTIFICATIONS` | Ongoing foreground service notification (API 33+) | Runtime (first connect) |
| `WRITE_SECURE_SETTINGS` | Toggle Android Wireless Debugging directly (`adb_wifi_enabled`) | Manual `adb shell pm grant` |
| `REQUEST_INSTALL_PACKAGES` | Launch the system installer for a downloaded, SHA-256-verified update APK | User toggle in Android "Install unknown apps" settings |
| `QUERY_ALL_PACKAGES` | Populate installed apps in `AppNotificationsScreen` | Install |

---

## 5b. In-App Updater

Android-only GitHub Releases updater for `HyperAfnan/Mconnect` (no Linux daemon or protocol involvement):

- **Triggers:** throttled cold-start check (at most once per 24 h), daily `UpdateCheckWorker` (WorkManager,
  `NetworkType.CONNECTED`), and the manual **Check for updates** button on `UpdatesScreen`. Checks are
  serialized with a mutex.
- **Release selection (`UpdatePolicy` / `UpdateVersion`):** queries
  `https://api.github.com/repos/HyperAfnan/Mconnect/releases?per_page=30` with its own plain (unpinned)
  `OkHttpClient`, ignores drafts, ignores prereleases unless the installed `versionName` itself contains `-`
  (prerelease/dev build), and compares SemVer tags (`v` stripped) against the installed `versionName`
  (falling back to `longVersionCode` vs `MAJOR*10000 + MINOR*100 + PATCH`). The signed asset
  `mconnect-<version>.apk` (never `-unsigned`) and `SHA256SUMS.txt` are selected; asset URLs must start with
  `https://github.com/HyperAfnan/Mconnect/releases/download/`. Empty release lists show "No releases published yet".
- **Preferences (`desx_update_prefs`):** `Automatically check for updates` (default on), `Install updates
  automatically` (default off), `Update notifications` (default on), plus `last_checked_at`, `last_notified_tag`,
  cached release JSON, and the verified APK path/version.
- **Notifications:** channel `desx_updates` (`IMPORTANCE_DEFAULT`, created in `DesxApp.onCreate`). When auto-install
  is off, an update notification is posted once per tag (content intent opens `UpdatesScreen`, action opens the
  install flow). When auto-install is on, the APK is downloaded to `cacheDir/updates/`, streamed SHA-256 is verified
  against `SHA256SUMS.txt`, and "Update ready to install" notification / foreground install request is raised.
  Notifications respect `Update notifications` and the Android 13+ `POST_NOTIFICATIONS` permission.
- **Install handoff (`UpdateInstaller` + `MainActivity`):** always foreground-initiated from `MainActivity`
  (`EXTRA_OPEN_UPDATES` / `EXTRA_INSTALL_UPDATE` deep links). If `canRequestPackageInstalls()` is false, it opens
  `Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES` for the package and continues on return; otherwise it launches the
  system installer via `FileProvider` (`dev.desx.fileprovider`, `cache-path updates/`). Android still asks the user
  to confirm the install; the system enforces matching signing keys.
- **Cleanup:** reaching an up-to-date check cancels the update notification and prunes cached APKs; `BootReceiver`
  on `MY_PACKAGE_REPLACED` calls `UpdateManager.onPackageReplaced()` to drop stale notifications/cache.

---

## 6. Build, Release Minification & Tests

- **Release builds** (`android/app/build.gradle.kts`) enable `isMinifyEnabled = true` and `isShrinkResources = true`
  with ProGuard rules in `android/app/proguard-rules.pro` (shrinking the APK from ~14 MB to ~2.4 MB).
- **Signing & versioning** read optional `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
  `ANDROID_KEY_PASSWORD`, `VERSION_CODE`, and `VERSION_NAME` environment variables.
- **Unit tests** live under `android/app/src/test/java/dev/desx/` (`ClipboardSyncManagerTest`,
  `DiscoveredDeckTest`, `OggOpusStitcherTest`, `RecordingSessionValidationTest`, `ScreenShareProtocolTest`,
  `TlsPinningTrustManagerTest`, `WidgetActionReceiverTest`, `WirelessAdbProtocolTest`,
  `TempDevModeControllerTest`, `TempDevModeFeatureTest`, `LaunchPolicyTest`, `PairingExitPolicyTest`,
  `ScreenShareAdbPolicyTest`, `UpdateVersionTest`, `UpdatePolicyTest`, `UpdateApiTest`, `ApkDownloaderTest`).

```bash
cd android

# 1. Run unit tests
./gradlew testDebugUnitTest

# 2. Build debug APK
./gradlew assembleDebug

# 3. Build minified release APK (signed if env vars are set)
./gradlew assembleRelease

# 4. Install on connected phone
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## 7. Screen Share, Wireless ADB & Session Navigation Guarantees

### 7.1 Confirm + restore for Android debugging settings (ACONN-04 / AFEAT-01 / AUI-03)

Starting a wireless screen share may require Android **Developer Options** (`development_settings_enabled`)
and **Wireless Debugging** (`adb_wifi_enabled`). Those settings are security-relevant, so the app never
flips them silently:

- **Explicit confirmation (`ControlScreen`).** When `WRITE_SECURE_SETTINGS` is granted and Wireless
  Debugging is currently off, tapping the **Screen** tile shows a Material 3 `AlertDialog`
  (`screen_share_confirm_title` / `screen_share_confirm_message`). **Cancel** leaves the device
  untouched; **Enable & share** proceeds through `DeckSession.startScreenShareConfirmed()`, which
  routes enablement through `TempDevModeController.ensureFeatureDevMode("screen_share")`.
- **Dialog-less surfaces (Quick Settings tile, home-screen widget).** `ScreenShareTileService` and
  `WidgetActionReceiver` call `ScreenShareAdbPolicy.unconfirmedStartAllowed(...)` first. When enabling
  prerequisites would be required they show `screen_share_needs_confirmation` and return — no Android
  settings are written and no `screen_share_start` is sent. They may only start directly when Wireless
  Debugging is already on (or the app lacks `WRITE_SECURE_SETTINGS`, so no mutation is possible).
- **Wireless ADB (`Enable & Connect`).** An explicit request for ADB over Wi-Fi is allowed to enable its
  prerequisites, but it is disclosed with `wireless_adb_disclosure` (toast) and also routed through
  `TempDevModeController.ensureFeatureDevMode("wireless_adb")`. It is restored on wireless-ADB
  disconnect, explicit session disconnect, remote `adb_wireless_set_enabled=false`, and cold start.
- **Feature-scoped restore.** `TempDevModeStore` now persists a `TempDevFeatureRecord` per feature
  (`screen_share`, `wireless_adb`) in `desx_temp_dev_mode_prefs`: whether Developer Options / Wireless
  Debugging were already on and whether this feature enabled them. Records survive process death and
  are reconciled on cold start (`reconcileInitial`). Restore only disables settings the feature itself
  turned on; values the user already had on are preserved, and an armed Temporary developer mode keeps
  Developer Options on (feature restore never fights it). When two features share the same settings the
  restore obligation is handed over so the settings are restored only when the last feature releases.
- **Restore triggers.** Successful `stopScreenShare`, a desktop-initiated stop observed through
  `screen_share_state` (`active` → inactive in `DeckSession`), explicit `session.disconnect()` (via
  `TempDevModeController.onUserDisconnect()`), controller-driven disable (`disableNow`, e.g. grace
  timer / user-disconnect path), wireless-ADB disconnect / remote disable, and cold-start reconcile.
- **Single writer.** All writes to `development_settings_enabled` / `adb_wifi_enabled` /
  `adb_enabled` go through `WirelessAdbManager` inside `dev.desx.adb` (the `DevSettingsGateway` and
  `TempDevModeController`); `DeckSession`, `MainActivity`, tiles and widgets never call those setters
  directly. `TempDevModeController` serializes feature operations under its own lock, so the new
  feature paths cannot interleave with the temporary-developer-mode state machine.

### 7.2 Explicit Disconnect survives Activity recreation (AUI-01)

`MainActivity`'s `LaunchedEffect(Unit)` no longer auto-connects or flips `HOME → CONTROL` when
`connectionManager.isUserDisconnected` is set. The decision is delegated to the pure helper
`LaunchPolicy.resolveLaunchDecision(...)`:

- an explicit **Disconnect** survives rotation/theme change/process recreation: the restored `HOME`
  screen stays put, no `session.connect(...)` is issued, and `isUserDisconnected` remains set;
- an explicit user connect (`session.connect(...)`) resets the flag via `resetUserDisconnect()`, so
  normal auto-connect and the `HOME → CONTROL` flip resume afterwards;
- audio preference loading stays in the same effect but is independent and idempotent (settings persist
  each change immediately), so it can never reverse an explicit disconnect.

### 7.3 Back / Cancel out of PairingScreen keeps a live connection (AUI-02)

Visiting **Pair new device** (`SCAN`) and backing out must not tear down an existing authenticated
connection. `MainActivity` tracks `pairingConnectionInitiated`, set to `true` only when `onPairSuccess`
starts a pairing connect (and reset when entering `SCAN`). Top-bar/system **Back** and the
`PairingScreen` **Cancel** button consult the pure helper `PairingExitPolicy`:

- no pairing connect started during this `SCAN` visit → **keep the connection** (the `CONNECTED`
  session continues) and return to `previousRoot` (`CONTROL` when the visit started from a live
  connection);
- a pairing connect was started → tear it down via `session.disconnect()` (not
  `connectionManager.disconnect()`), so foreground-service and temporary-developer-mode cleanup run,
  then return to `previousRoot`.

Back/Cancel behaviour has no live-device verification in this environment; JVM unit tests
(`LaunchPolicyTest`, `PairingExitPolicyTest`, `ScreenShareAdbPolicyTest`, `TempDevModeFeatureTest`,
`TempDevModeControllerTest`) plus deterministic state simulations cover the decision logic, while real
`Settings.Global` writes and Compose dialog rendering remain hardware/emulator follow-ups.

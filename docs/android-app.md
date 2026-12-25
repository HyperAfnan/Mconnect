# Android Application (`android/`)

| | |
|---|---|
| **Audience** | Android developers, contributors, UI/UX designers |
| **Status** | Implemented & Live Verified |
| **Verified against** | `bb72949`, 2026-12-26 (`compileSdk = 34`, `targetSdk = 34`, `minSdk = 26`, `versionName = 0.1.0`) |
| **Source of truth** | `android/app/src/main/java/dev/desx/`, `android/app/src/main/AndroidManifest.xml`, `android/app/build.gradle.kts` |

The MConnect Android application is built with Kotlin and Jetpack Compose using Material 3 (M3). It acts as a macro
keypad, system monitor, low-latency 48 kHz phone microphone, virtual camera streamer, wireless ADB / screen-share
companion, notification mirror, clipboard synchronizer, and home-screen / Quick Settings control surface.

---

## 1. Package & Architecture Map

```mermaid
flowchart TD
    subgraph AppRoot["Application Root"]
        App["DesxApp : Application"]
        Session["DeckSession (Singleton)"]
        Activity["MainActivity (Single Activity)"]
    end

    subgraph ServiceLayer["Services, Tiles & Receivers"]
        FGS["DeckService (connectedDevice|microphone|camera)"]
        NotifListener["DeckNotificationListenerService"]
        Boot["BootReceiver"]
        Worker["ReconnectWorker (WorkManager)"]
        Widget["DeckActionsWidgetProvider + WidgetActionReceiver"]
        Tiles["6 Quick Settings TileServices"]
    end

    subgraph CoreManagers["Core Managers"]
        Conn["DeckConnectionManager (OkHttp WSS)"]
        Tls["TlsPinningTrustManager (SHA-256 Pin)"]
        Auto["AutoConnectCoordinator"]
        Pairing["PairingManager (Encrypted Prefs)"]
        Discovery["DeckDiscoveryService + NetworkConnectivityMonitor"]
        Audio["PhoneMicStreamer + OpusEncoderWrapper + OggOpusStitcher"]
        Camera["PhoneCameraStreamer + CameraStreamClient"]
        Clip["ClipboardSyncManager"]
        Adb["WirelessAdbManager + ScreenSharePrefs"]
        Layout["DeckLayoutManager"]
    end

    subgraph UILayer["Jetpack Compose UI (Material 3)"]
        Header["DeckHeader"]
        Tabs["DeckScreen + ToolsAndDevicesTab"]
        DeckTab["MacroDeckTab"]
        Cards["Cards (Bluetooth, Camera, Clipboard, Discord, OBS, Notifications, WirelessAdb, Battery)"]
        Sheets["Sheets (SystemMetricsSheet, NotificationFilterSheet)"]
    end

    App --> Session
    Session --> Conn
    Session --> Auto
    Session --> Pairing
    Session --> Layout
    Session --> Discovery
    Session --> Audio
    Session --> Clip
    Session --> Adb
    Session --> FGS
    Conn --> Tls
    Conn --> Camera
    Boot --> Worker
    Widget --> FGS
    Tiles --> FGS
    Activity --> Tabs
    Tabs --> Header
    Tabs --> DeckTab
    Tabs --> Cards
    Tabs --> Sheets
```

### Module Responsibilities

| Package | Key Classes | Responsibility |
|---|---|---|
| `dev.desx` | `MainActivity`, `DesxApp` | Process lifecycle anchor, permission launchers, and navigation host. |
| `dev.desx.session` | `DeckSession` | Application-scoped coordinator owning connection, pairing, discovery, clipboard, ADB, and audio managers. |
| `dev.desx.service` | `DeckService`, `BootReceiver`, `ReconnectWorker` | Foreground service anchor (`connectedDevice\|microphone\|camera`, wake lock, ongoing notification), boot/update receiver, and WorkManager reconnect scheduling. |
| `dev.desx.notifications` | `DeckNotificationListenerService`, `NotificationFilterManager` | Notification listener service (mirroring/dismissals) and per-package filter preferences. |
| `dev.desx.connection` | `DeckConnectionManager`, `AutoConnectCoordinator`, `TlsPinningTrustManager` | OkHttp WSS client, command correlation (10 s timeout), auto-reconnect coordination, and SHA-256 certificate pinning. |
| `dev.desx.discovery` | `DeckDiscoveryService`, `NetworkConnectivityMonitor` | mDNS (`NsdManager`) + UDP broadcast discovery with `MulticastLock`, plus network-change callbacks. |
| `dev.desx.pairing` | `PairingManager`, `QrPayload` | Android Keystore-backed `EncryptedSharedPreferences` storage for paired decks and bearer tokens. |
| `dev.desx.audio` | `PhoneMicStreamer`, `OpusEncoderWrapper`, `OggOpusStitcher`, `PhoneMicTileService`, `MicRecordTileService` | Real-time 48 kHz PCM capture, Opus frame encoding, lossless Ogg stitching, and Quick Settings tiles. |
| `dev.desx.camera` | `PhoneCameraStreamer`, `CameraStreamClient`, `VirtualCameraTileService` | CameraX + H.264 `MediaCodec` encoder (`1920x1080` @ `30fps`), TLS TCP stream client (`:8766`), and Quick Settings tile. |
| `dev.desx.clipboard` | `ClipboardSyncManager`, `ClipboardTileService` | Bidirectional clipboard sync (UTF-8 & JSON-escaped 1 MiB guard) and Quick Settings tile. |
| `dev.desx.adb` | `WirelessAdbManager`, `WirelessAdbTileService` | Wireless Debugging toggle (`WRITE_SECURE_SETTINGS`), Developer Options launcher, and Quick Settings tile. |
| `dev.desx.screen` | `ScreenSharePrefs`, `ScreenShareTileService` | Persisted `scrcpy` options and Quick Settings tile for wireless screen sharing. |
| `dev.desx.widget` | `DeckActionsWidgetProvider`, `WidgetActionReceiver` | Exported home-screen widget provider paired with unexported (`exported="false"`) action receiver for `TOGGLE_*` intents. |
| `dev.desx.model` | `WireMessage`, `DeckTile`, `DiscoveredDeck`, `Protocol.kt` | Wire protocol models, endpoint validation, and macro tile definitions. |
| `dev.desx.ui.theme` | `Color.kt`, `Theme.kt`, `ExtendedColors.kt`, `Type.kt` | Material 3 dynamic color scheme, semantic tokens (`success`, `warning`, `info`), and typography. |
| `dev.desx.ui.cards` | `BatteryOptimizationCard`, `BluetoothAudioCard`, `CameraControlCard`, `ClipboardControlCard`, `DiscordVcCard`, `NotificationSyncCard`, `ObsStudioCard`, `ToolsAndDevicesTab`, `WirelessAdbCard` | Material 3 cards for desktop peripherals, wireless ADB, and device controls. |
| `dev.desx.ui.sheets` | `SystemMetricsSheet`, `NotificationFilterSheet` | Modal bottom sheets for process management and notification package filtering. |
| `dev.desx.ui.macro` | `MacroDeckTab`, `DeckTileGrid`, `DeckTileButton` | Tactile keycap macro button grid. |
| `dev.desx.ui.audio` | `AudioTuningSection`, `MicLevelMeter` | Microphone gain, DSP toggles, source mode, and live level meter. |
| `dev.desx.ui.components` | `DeckHeader` | Top app bar and connection/RAM telemetry badge. |

---

## 2. Material 3 Design System & Dynamic Theming

1. **Dynamic Wallpaper Theming (`dynamicDarkColorScheme`):** Derives primary, secondary, tertiary, and surface tones on
   Android 12+, with a curated dark fallback palette on Android 8–11.
2. **Semantic Color Tokens (`ExtendedColorScheme`):** Custom composition local providing `success`, `warning`, and `info`
   roles with paired container/content colors.
3. **Canonical M3 Components:** `TopAppBar`, `TabRow`, `OutlinedCard`, `FilterChip`, `AssistChip`, `FilledTonalButton`,
   `OutlinedTextField`, and `ModalBottomSheet`.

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
| `QUERY_ALL_PACKAGES` | Populate installed apps in Notification Filter sheet | Install |

---

## 6. Build, Release Minification & Tests

- **Release builds** (`android/app/build.gradle.kts`) enable `isMinifyEnabled = true` and `isShrinkResources = true`
  with ProGuard rules in `android/app/proguard-rules.pro` (shrinking the APK from ~14 MB to ~2.4 MB).
- **Signing & versioning** read optional `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
  `ANDROID_KEY_PASSWORD`, `VERSION_CODE`, and `VERSION_NAME` environment variables.
- **Unit tests** live under `android/app/src/test/java/dev/desx/` (`ClipboardSyncManagerTest`,
  `DiscoveredDeckTest`, `OggOpusStitcherTest`, `RecordingSessionValidationTest`, `ScreenShareProtocolTest`,
  `TlsPinningTrustManagerTest`, `WidgetActionReceiverTest`, `WirelessAdbProtocolTest`).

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

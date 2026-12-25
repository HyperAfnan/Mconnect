# Android Application (`android/`)

| | |
|---|---|
| **Audience** | Android developers, contributors, UI/UX designers |
| **Status** | Implemented & Live Verified |
| **Verified against** | `29bb5ce` + realme RMX3868 (Android 14, API 34), 2026-11-11 |
| **Source of truth** | `android/app/src/main/java/dev/desx/`, `AndroidManifest.xml`, `build.gradle.kts` |

The MConnect Android application is built with modern Kotlin and 100% Jetpack Compose using the Material 3 (M3) design system. It functions as an interactive macro keypad, real-time system monitor, low-latency 48kHz phone microphone, virtual camera streamer, notification mirror, and clipboard synchronizer.

---

## 1. Package & Architecture Map

```mermaid
flowchart TD
    subgraph AppRoot["Application Root"]
        App["DesxApp : Application"]
        Session["DeckSession (Singleton)"]
        Activity["MainActivity (Single Activity)"]
    end

    subgraph ServiceLayer["Service Layer"]
        FGS["DeckService (Foreground Service)"]
        NotifListener["DeckNotificationListenerService"]
    end

    subgraph CoreManagers["Core Managers"]
        Conn["DeckConnectionManager (OkHttp WS)"]
        Pairing["PairingManager (Encrypted Prefs)"]
        Layout["DeckLayoutManager (Tiles Grid)"]
        Discovery["DeckDiscoveryService (NSD)"]
        Mic["PhoneMicStreamer (AudioRecord + libopus)"]
        Stitcher["OggOpusStitcher (MediaStore)"]
    end

    subgraph UILayer["Jetpack Compose UI (Material 3)"]
        Header["DeckHeader (TopAppBar + RAM Badge)"]
        Tabs["DeckScreen (TabRow Navigation)"]
        DeckTab["MacroDeckTab (Tactile OutlinedCards)"]
        Cards["Cards (Bluetooth, Camera, Clipboard, Discord, OBS, Notifications)"]
        Sheets["Sheets (SystemMetricsSheet, NotificationFilterSheet)"]
    end

    App --> Session
    Session --> Conn
    Session --> Pairing
    Session --> Layout
    Session --> Discovery
    Session --> Mic
    Session --> FGS
    Activity --> Tabs
    Tabs --> Header
    Tabs --> DeckTab
    Tabs --> Cards
    Tabs --> Sheets
```

### Module Responsibilities

| Package | Key Classes | Responsibility |
|---|---|---|
| `dev.desx` | `MainActivity`, `DesxApp` | Process lifecycle anchor and navigation host. |
| `dev.desx.session` | `DeckSession` | Application-scoped coordinator managing connection, pairing, and audio. |
| `dev.desx.service` | `DeckService`, `DeckNotificationListenerService` | Foreground service anchor (wake lock, ongoing notification) and notification mirror. |
| `dev.desx.connection` | `DeckConnectionManager` | OkHttp WebSocket, command correlation with 10s timeout, event dispatcher. |
| `dev.desx.audio` | `PhoneMicStreamer`, `OpusEncoderWrapper`, `OggOpusStitcher` | Real-time 48kHz PCM capture, libopus frame encoding, Ogg container stitching. |
| `dev.desx.discovery` | `DeckDiscoveryService` | Android Network Service Discovery (mDNS) with MulticastLock. |
| `dev.desx.pairing` | `PairingManager`, `QrPayload` | Encrypted storage of paired deck UUIDs and bearer authentication tokens. |
| `dev.desx.model` | `WireMessage`, `DeckTile`, `DiscoveredDeck` | Protocol models, JSON serializers, tile descriptors. |
| `dev.desx.ui.theme` | `Theme.kt`, `ExtendedColors.kt`, `Type.kt` | Material 3 dynamic color scheme, semantic tokens (`success`, `warning`, `info`), typography. |
| `dev.desx.ui.cards` | `CameraControlCard`, `ClipboardControlCard`, `DiscordVcCard`, `NotificationSyncCard`, `ObsStudioCard`, `BluetoothAudioCard` | Material 3 cards for desktop peripheral integration. |
| `dev.desx.ui.sheets` | `SystemMetricsSheet`, `NotificationFilterSheet` | Modal bottom sheets for process management and package filtering. |
| `dev.desx.ui.macro` | `MacroDeckTab`, `DeckTileButton` | Tactile keycap macro button grid. |

---

## 2. Material 3 Design System & Dynamic Theming

The UI follows 100% Material 3 specifications without hardcoded legacy colors:

1. **Dynamic Wallpaper Theming (`dynamicDarkColorScheme`):**
   - Automatically derives primary, secondary, tertiary, and surface tones from the user's Android 12+ wallpaper.
   - Falls back gracefully to a curated dark palette on Android 11 and below.
2. **Semantic Color Tokens (`ExtendedColorScheme`):**
   - Custom composition local providing semantic status colors across all components:
     - `success` / `onSuccess` / `successContainer` (active connections, synced state, online indicators).
     - `warning` / `onWarning` / `warningContainer` (pairing in progress, muted state, high RAM usage).
     - `info` / `onInfo` / `infoContainer` (telemetry badges, discovery status).
3. **Tactile Keycaps:**
   - `DeckTileButton` uses elevated `OutlinedCard` containers with micro-borders, tactile pressed animations, and dynamic ripple feedback.
4. **Canonical M3 Components:**
   - Replaced all ad-hoc boxes with `TopAppBar`, `TabRow`, `FilterChip`, `AssistChip`, `FilledTonalButton`, `OutlinedTextField`, and `ModalBottomSheet`.

---

## 3. Foreground Service & Lifecycle Management

To prevent Android's aggressive Doze mode from killing the background connection or dropping the phone microphone during Discord calls:

- **Service Declaration:** Declared in `AndroidManifest.xml` with:
  ```xml
  android:foregroundServiceType="connectedDevice|microphone"
  ```
- **Process Persistence:** Long-lived state resides in `DesxApp.session`, not inside `MainActivity`. Rotating the device or navigating away does not tear down the WebSocket, drop audio, or interrupt recording.
- **Wake Lock Protection:** `DeckService` acquires a `PARTIAL_WAKE_LOCK` upon connection and releases it cleanly on explicit disconnect.
- **Promotion Sequence:** When the user enables the phone microphone, `DeckService` is promoted to include the `microphone` foreground service type **before** starting `AudioRecord`.

---

## 4. Audio Pipeline & Ogg Stitching

```mermaid
sequenceDiagram
    participant Mic as AudioRecord (48kHz Mono)
    participant DSP as NoiseSuppressor / AcousticEchoCanceler
    participant Enc as libopus (20ms frames)
    participant WS as WebSocket (:8765)
    participant Daemon as mconnect Server
    participant Storage as MediaStore / Stitcher

    Mic->>DSP: Raw PCM Audio
    DSP->>Enc: Processed PCM
    Enc->>WS: Binary Frame (0x01 Opus Prefix)
    WS->>Daemon: Stream Ingest
    Note over Daemon: Discord VC Recording Active
    Daemon-->>WS: 10s Segment Chunks (Base64)
    WS-->>Storage: Cache chunk in app storage
    Note over Storage: Call Concluded
    Storage->>Storage: OggOpusStitcher unifies segments into Single .opus file
    Storage->>Storage: Insert into MediaStore (Music/MConnect)
```

1. **AudioRecord Ingest:** Samples at 48,000 Hz, 16-bit PCM mono.
2. **Hardware DSP:** Attaches Android hardware `NoiseSuppressor` and `AcousticEchoCanceler` where supported.
3. **Software Encoding:** Encodes 20 ms audio buffers using native `libopus` (Opus Voice mode, 32 kbps).
4. **Binary Wire Format:** Binary frames start with `0x01` (Opus) followed by the compressed payload.
5. **Lossless Stitching:** Call recording segments downloaded from the desktop are losslessly concatenated by `OggOpusStitcher` without transcoding, preserving original timestamps and metadata.

---

## 5. Permissions Matrix

| Permission | Rationale | Requested When |
|---|---|---|
| `INTERNET` | WebSocket client communication | Install |
| `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | Wi-Fi IP and connectivity checks | Install |
| `CHANGE_WIFI_MULTICAST_STATE` | Receiving mDNS broadcast packets | Discovery Start |
| `CAMERA` | QR code scanning and Virtual Camera streaming | Camera Feature Use |
| `RECORD_AUDIO` | Phone microphone streaming | Microphone Feature Use |
| `POST_NOTIFICATIONS` | Ongoing foreground service notification (API 33+) | First Connect |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Persistent background WebSocket connection | Install |
| `FOREGROUND_SERVICE_MICROPHONE` | Streaming microphone audio while screen is off | Mic Feature Use |

---

## 6. Failure Modes & Mitigations

| Symptom | Cause | Mitigation / Recovery |
|---|---|---|
| Connection drops when screen turns off | Battery optimization killed the process | Disable battery optimization for MConnect in Android settings; verify `DeckService` ongoing notification is visible. |
| Camera preview shows black or fails to bind | Another app is holding exclusive camera lock | Close background camera apps and restart MConnect. |
| Audio has echo during Discord calls | Android hardware AEC not supported on hardware | Enable software AEC in `AudioTuningSection.kt`. |
| Notifications not mirroring to desktop | Notification Listener permission missing | Enable MConnect in Android "Device & app notifications" settings. |

---

## 7. Verification & Build

```bash
cd android

# 1. Run unit tests
./gradlew testDebugUnitTest

# 2. Build debug APK
./gradlew assembleDebug

# 3. Install on connected phone
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

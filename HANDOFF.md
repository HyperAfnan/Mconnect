# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phase 5 Complete — Full v1 Roadmap Delivered 🎉)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (All 5 Phases Completed ✅)

### 1. Linux Daemon (`linux/deckd`):
- **Core Skeleton & Local Identity (Phase 1):** Unprivileged Rust daemon running on Tokio runtime with configuration loaded from `~/.config/deck/config.toml` and stable persistent device UUID in `identity.json`.
- **Zero-Config Discovery & QR Pairing (Phase 2):** mDNS service advertiser for `_deck._tcp.local.`, terminal QR generator (`deckd pair`), and device credential management in `trusted_devices.toml` (`deckd devices`).
- **Secure Transport & Framing (Phase 3):** Asynchronous WebSocket server on `0.0.0.0:8765`. Handshake (`hello`/`welcome`/`auth_error`), mutual token verification, and keepalive `ping`/`pong`.
- **Native OS Integrations & Telemetry (Phase 5):**
  - **PipeWire Volume & Mute:** Uses `wpctl` with graceful ALSA fallback (`audio_volume_up`, `audio_volume_down`, `audio_mute_toggle`).
  - **Allowlisted Application Launching:** Safe, unprivileged spawn of web browser (`xdg-open`), terminal (`x-terminal-emulator` / default terminals), and desktop lock screen (`loginctl lock-session`, `swaylock`, `hyprlock`). Zero arbitrary shell execution over the wire.
  - **Real-Time RAM Telemetry:** Non-polling, lightweight reading from `/proc/meminfo` streamed every 3 seconds to active WebSocket subscribers via Tokio broadcast channel (`event` frame with `system_metrics`).
- **Systemd Packaging & Install Automation (Phase 5):**
  - Systemd user service unit in `packaging/deckd.service`.
  - Native installer script in `packaging/install.sh` (`~/.local/bin/deckd` install + `systemctl --user daemon-reload`).
- **Wayland / X11 System Tray Applet (`deckd-tray`):**
  - Native FreeDesktop/KDE `StatusNotifierItem` integration via `ksni`, rendering directly on **Waybar** (running in Niri Wayland session).
  - Dynamic status indicator displaying live connection count and last connected phone name.
  - One-click **"Pair New Device (QR)"** spawning clean dark-mode GTK4/Adwaita modal dialog (`zenity`) with auto-dismissal upon phone scan & pair approval.
  - Paired devices submenu supporting one-click revocation of individual phone credentials.
  - Quick action to copy WebSocket endpoint URL to clipboard via `wl-copy`.
  - Service controls to restart or stop `deckd.service`.
- **Resource Footprint & Quality:**
  - Binary Size: **3.8 MB** release binary (`linux/deckd/target/release/deckd`).
  - Running Memory: **~8.1 MB RSS** including D-Bus tray service and WebSocket server (well below the 20 MB target).
  - Tests: **7/7 unit tests passing** (`cargo test`).
  - Lints: **0 warnings** (`cargo clippy`).

### 2. Android Client (`android/`):
- **Discovery & QR Scanner (Phase 2):**
  - `DeckDiscoveryService`: Scans local Wi-Fi for `_deck._tcp.` using Android `NsdManager` with `WifiManager.MulticastLock`.
  - `PairingScreen`: CameraX live QR scanner decoding connection payload with manual JSON fallback.
- **Persistent Transport & Resilient Backoff (Phase 3):**
  - `DeckConnectionManager`: OkHttp WebSocket client with exponential backoff reconnection (1s -> 30s max delay) on Wi-Fi drops or daemon restart.
- **Interactive Control Deck Dashboard (Phase 4):**
  - 2-column stream-deck responsive grid with animated scale press physics and tactile haptic feedback.
  - Visual status feedback (green flash on success, red on failure).
  - Custom button persistence in local storage (`DeckLayoutManager`).
- **Live Host Telemetry Monitoring (Phase 5):**
  - Live RAM badge in TopAppBar (`RAM: xx.x%`) updated dynamically from incoming `event` frames.
  - Visual high-memory alert threshold (> 90% triggers red warning badge).
  - Instant cleanup of metrics state on disconnect.
- **Build Status:** Cleanly compiled and assembled debug APK (`android/app/build/outputs/apk/debug/app-debug.apk`, 18 MB).
- **Physical Device Deployment:** Installed and successfully launched on connected phone (`RMX3868` / Realme) via ADB.

---

## 📝 Recent Changes (Phase 2: OBS Studio Remote Production Deck Complete)
- **Linux Daemon (`linux/deckd/src/actions/obs.rs`):**
  - Native OBS process detection via `/proc` scanner checking for `obs` process.
  - Implemented lightweight OBS-WebSocket v5 client utilizing `tokio-tungstenite`:
    - Handles Hello (op 0), Identify (op 1), Identified (op 2), and Request/Response (op 6/7).
    - Queries active scene (`currentProgramSceneName`), full scene list, recording status (`GetRecordStatus`), and virtual camera status (`GetVirtualCamStatus`).
  - Implemented OBS actions in `actions/obs.rs` and dispatched in `actions/mod.rs`:
    - `obs_set_scene`: Switches active program scene (`SetCurrentProgramScene`).
    - `obs_toggle_record`: Toggles recording start/stop (`ToggleRecord`).
    - `obs_toggle_virtual_cam`: Toggles virtual camera on/off (`ToggleVirtualCam`).
    - `obs_toggle_source`: Toggles source visibility in scene (`SetSceneItemEnabled`).
    - `obs_toggle_window`: Uses Niri Wayland IPC (`niri msg action focus-window --id <id>`) to focus or toggle the OBS window on the desktop.
  - Added live `obs_state` event broadcast in `linux/deckd/src/actions/metrics.rs`.
  - Added unit tests (11/11 passing) verified against the live OBS Studio instance on Arch Linux.
  - Deployed release binary to `~/.local/bin/deckd` under `deckd.service`.
- **Android App (`android/`):**
  - Added `ObsStateData` model to `Protocol.kt`.
  - Updated `DeckConnectionManager.kt` with `obsState` StateFlow and helper methods (`setObsScene`, `toggleObsRecord`, `toggleObsVirtualCam`, `toggleObsWindow`).
  - Enhanced `DeckScreen.kt`:
    - Added contextual **OBS Studio Card** that automatically animates into view when OBS is running.
    - Features live `REC` and `CAM` status badges.
    - Added Record toggle button (turns solid red with "Stop Rec" when recording).
    - Added Virtual Cam toggle button (turns solid cyan with "Stop Cam" when active).
    - Added desktop window focus button (`Icons.Default.OpenInNew`).
    - Added horizontal scrollable scene chips row highlighting the active scene in real-time, allowing one-tap scene switching.
  - Wired in `MainActivity.kt`, compiled with single worker, and installed to phone via ADB.
- **Protocol Spec:** Updated `protocol/v1.md` documenting `obs_state` event and OBS commands.

---

## 🏛️ Decisions & Rationales
1. **Native OBS-WebSocket v5 over Generic Emulation:** Communicating directly with OBS-WebSocket v5 on port 4455 allows full bidirectional sync without third-party middleman tools or plugins.
2. **Niri Wayland IPC for Desktop Window Focus:** Using `niri msg windows` and `niri msg action focus-window --id` provides native compositor-level window focusing without requiring X11 hacks.
3. **Contextual UI Hoisting:** The OBS deck only appears when OBS is running on the host, keeping the phone screen clean and uncluttered during everyday desktop use.

---

## 🚀 Next Steps (Phase 3: Discord Voice Channel Intelligence & Audio Routing)
1. **Discord VC Detection:** Monitor PipeWire audio streams for active `WEBRTC VoiceEngine` uncorked `recStream` + `playStream` nodes under `application.process.binary = "Discord"`.
2. **Feature A: Record VC (Everyone's Audio):** Spawn PipeWire recording pipeline capturing both Discord output (everybody in VC) and the host microphone input, saving to `~/Recordings/discord_vc_<timestamp>.wav`.
3. **Feature B: Phone as Desktop Microphone:** Implement low-latency audio capture on Android (`AudioRecord` 48kHz PCM) and stream over UDP to a dedicated PipeWire virtual microphone sink (`desx_mic`) on Linux.
4. **Android Call Deck:** Contextual banner with Call Recording toggle (timer + waveform) and Phone Mic toggle (with physical MUTE button).

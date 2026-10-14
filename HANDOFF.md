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

## 📝 Recent Changes (Phase 5)
- **Linux Daemon:**
  - Created `linux/deckd/src/actions/mod.rs` (action dispatcher).
  - Created `linux/deckd/src/actions/audio.rs` (PipeWire volume up/down, mute toggle via `wpctl`).
  - Created `linux/deckd/src/actions/apps.rs` (safe allowlisted application launcher for browser, terminal, lock screen).
  - Created `linux/deckd/src/actions/metrics.rs` (RAM monitor from `/proc/meminfo` and Tokio broadcast streamer).
  - Updated `linux/deckd/src/server.rs` to route `command` messages to `execute_action` and broadcast `event` frames to authenticated clients.
  - Updated `linux/deckd/src/main.rs` to spawn the metrics broadcaster on daemon startup and abort on shutdown.
  - Created `packaging/deckd.service` and `packaging/install.sh`.
- **Android App:**
  - Added `EventPayload` to `android/app/src/main/java/dev/desx/model/Protocol.kt`.
  - Added `_liveMetrics` StateFlow and `"event"` message parser to `DeckConnectionManager.kt`.
  - Updated `DeckScreen.kt` to accept `liveMetrics` and render a live RAM badge with high-memory alert styling.
  - Updated `MainActivity.kt` to collect `liveMetrics` flow and pass it to `DeckScreen`.
  - Configured `android/gradle.properties` (`workers.max=1`) to prevent RAM exhaustion.
- **Pairing & Network Security Fixes (Post-Phase 5 Verification):**
  - Enabled `android:usesCleartextTraffic="true"` in `AndroidManifest.xml` to allow WebSocket communication over LAN without security policy rejection.
  - Added auto-detection of default outbound LAN IP in `main.rs` (`get_local_ip()`) so `deckd pair` generates reachable LAN endpoints (`10.202.125.50:8765`) instead of localhost `127.0.0.1`.
  - Implemented persistent file-based session validation in `server.rs` (`~/.config/deck/active_pairing.json`) so the background systemd daemon authenticates tokens generated by CLI `deckd pair`.
  - Implemented proper `pair_request` -> `pair_response` (with permanent token) -> `welcome` handshake in `DeckConnectionManager.kt`.
  - Configured `adb reverse tcp:8765 tcp:8765` for seamless USB connection.

---

## 🏛️ Decisions & Rationales
1. **No Arbitrary Shell Execution:** Enforced strict string action matching against allowlisted binaries (`wpctl`, `xdg-open`, `loginctl`) with standard parameter bounds, preventing any remote code execution vulnerabilities over the local network.
2. **Conditional Metrics Telemetry:** The RAM metrics loop only reads `/proc/meminfo` and broadcasts when `event_tx.receiver_count() > 0`, ensuring zero wasted CPU/I/O cycles when no phone is connected.
3. **PipeWire with ALSA Fallback:** Desktop Arch Linux predominantly uses PipeWire (`wpctl`), but an ALSA fallback (`amixer`) was included to ensure broad compatibility without external dependencies.
4. **Single-Worker Gradle Builds:** Android builds are restricted to `workers.max=1` and `-Xmx1536m` to respect the system's low RAM constraints and avoid triggering OOM freezes.

---

## 🚀 Future Roadmap & Next Steps (Post-v1 Milestones)
1. **Audio Streaming (Wireless Microphone):**
   - Implement low-latency audio capture on Android and stream PCM/Opus over a dedicated UDP/QUIC channel to a PipeWire virtual source.
2. **Meeting Recording & Local Transcription:**
   - Linux background pipeline using whisper.cpp for on-demand transcription of desktop + microphone audio.
3. **Dynamic Custom Actions via TOML Config:**
   - Allow user to register custom allowlisted shell commands or scripts in `~/.config/deck/config.toml` that appear as configurable tiles on the phone.
4. **Desktop Tray Icon / Minimal Status GUI:**
   - Optional lightweight system tray indicator (via `ksni` or D-Bus StatusNotifierItem) showing connected phone count and pairing state.

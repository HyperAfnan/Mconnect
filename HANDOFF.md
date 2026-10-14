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

## 📝 Recent Changes (Phase 1: High RAM Tasks & Process Manager Complete)
- **Linux Daemon (`linux/deckd/src/actions/processes.rs`):**
  - High-performance, zero-fork `/proc` memory parser inspecting `/proc/[pid]/statm` and `/proc/[pid]/comm`.
  - Calculates RSS in MB and memory percentage against total host RAM.
  - Implemented `get_top_ram_processes`: filters small threads (< 20MB) and returns top 10 memory consumers sorted descending.
  - Implemented `kill_process`: sends `SIGTERM` / `SIGKILL` to target PID with strict safety whitelist preventing termination of systemd, deckd, niri, sway, pipewire, wireplumber, waybar, or PID <= 2.
  - Updated `linux/deckd/src/actions/metrics.rs`: attaches top `tasks` list to the existing 3-second `system_metrics` event broadcast.
  - Dispatched `process_kill` in `linux/deckd/src/actions/mod.rs`.
  - Added unit tests (9/9 passing) and verified with `cargo clippy` (0 warnings).
  - Built release binary and deployed to `~/.local/bin/deckd` under `deckd.service`.
- **Android App (`android/`):**
  - Extended wire model in `Protocol.kt` with `ProcessTask` data class and updated `SystemMetricsData`.
  - Updated `DeckConnectionManager.kt` with `killProcess(pid, force)` sending structured `process_kill` command with PID parameters.
  - Enhanced `DeckScreen.kt`:
    - Made RAM badge in TopAppBar interactive (`RAM xx.x% ▾`).
    - Added `ModalBottomSheet` displaying live top RAM-consuming tasks with PID tags, MB usage, percentage, and colored memory load indicators.
    - Added "End" button per task with confirmation feedback via `Snackbar`.
  - Wired callback in `MainActivity.kt`.
  - Successfully compiled debug APK with single worker and deployed to connected phone via ADB.
- **Protocol Spec:** Updated `protocol/v1.md` documenting `process_kill` action and `tasks` array in `system_metrics` event.

---

## 🏛️ Decisions & Rationales
1. **Direct `/proc` Parsing over Shell Subprocess:** Reading `/proc/[pid]/statm` directly in Rust takes < 50ms with zero child process overhead, avoiding spawning `ps` or `top` in a loop.
2. **Aggregated Telemetry in `system_metrics`:** Merging the top tasks list into the existing 3-second `system_metrics` broadcast minimizes WebSocket framing overhead and keeps the phone UI in lockstep with the host.
3. **Strict Termination Whitelist:** Hardcoded protection for init, daemon, compositor, audio servers, and display bars prevents accidental desktop crash from the phone.
4. **Single-Worker Gradle Builds:** Android builds remain strictly constrained to `workers.max=1` and `-Xmx1536m` to respect memory limits.

---

## 🚀 Next Steps (Phase 2: OBS Studio Remote Production Deck)
1. **Daemon Detection:** Detect whether OBS Studio is running (via `/proc` scanning or trying socket port `4455`).
2. **OBS-WebSocket Client:** Connect to OBS WebSocket v5 (auto-extracting port and auth from `~/.config/obs-studio/plugin_config/obs-websocket/config.json`).
3. **OBS Actions:** Implement `obs_set_scene`, `obs_toggle_record`, `obs_toggle_virtual_cam`, `obs_toggle_source`, and desktop window focus via `niri msg action focus-window`.
4. **Android Contextual Deck:** Render dedicated OBS Studio controls that automatically appear when OBS is active.

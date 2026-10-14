# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phase 4 Complete)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless control panel for an Arch Linux laptop via a lightweight Rust daemon (`deckd`).

---

## 🟢 Current State (Phases 1, 2, 3, and 4 Completed ✅)

### 1. Linux Daemon (`linux/deckd`):
- **WebSocket Transport Server (`src/server.rs`):** Asynchronous WebSocket server listening on `0.0.0.0:8765`. Handles handshake (`hello`/`welcome`), authentication against `trusted_devices.toml`, and keepalive.
- **mDNS Service Advertising (`src/discovery.rs`):** Advertises `_deck._tcp.local.` via `mdns-sd`.
- **One-Time QR Pairing Engine (`src/pairing.rs`):** Terminal QR generator (`deckd pair`) and device management (`deckd devices`).
- **Resource Footprint:** Idle memory: **4.8 MB RSS**, binary size: 2.3 MB. 6/6 tests pass, 0 clippy warnings.

### 2. Android Client (`android/`):
- **Interactive Control Deck Dashboard (`dev.desx.ui.DeckScreen`):**
  - Stream-deck responsive action tile grid (Volume Up, Volume Down, Mute, Browser, Terminal, Lock Screen).
  - Tactile haptic feedback on button presses (`HapticFeedbackType.LongPress`).
  - Animated press physics (scale down) and color-coded execution status feedback (green pulse on success, red on failure).
  - Top app bar with live host status dot, connection state, and disconnect action.
- **Tile Layout Management (`dev.desx.model.DeckLayoutManager`):**
  - Custom button positions and actions are stored in local encrypted preferences.
- **Persistent Transport & Discovery:**
  - `DeckConnectionManager.kt`: Automatic exponential backoff (1s -> 30s) reconnect engine.
  - `DeckDiscoveryService.kt`: `NsdManager` mDNS scanner with `WifiManager.MulticastLock`.
  - `PairingScreen.kt`: CameraX QR scanner with manual JSON fallback.
- **Build Status:** APK compiled and assembled cleanly (`app-debug.apk`, 18 MB).

---

## 📝 Recent Changes (Phase 4)
- Created `android/app/src/main/java/dev/desx/model/DeckTile.kt` with customizable tiles and default assignments.
- Implemented `android/app/src/main/java/dev/desx/ui/DeckScreen.kt` with Jetpack Compose LazyVerticalGrid, haptics, and response animations.
- Updated `android/app/src/main/java/dev/desx/MainActivity.kt` to navigate seamlessly to `DeckScreen` when `CONNECTED` and route action commands.
- Verified compilation and assembly with single Gradle worker under strict RAM limits.

---

## 🚀 Immediate Next Steps (Starting Phase 5: Native Linux Integrations, Metrics & Service Packaging)
1. **Linux Native Actions (`linux/deckd/src/actions/`):**
   - Implement `audio.rs`: Control PipeWire volume and toggle mute using `wpctl`.
   - Implement `apps.rs`: Launch allowlisted applications (e.g. browser, terminal, lock screen) safely without arbitrary shell execution.
   - Implement `metrics.rs`: Read Linux system RAM from `/proc/meminfo` and stream live `event` frames.
2. **Desktop Service Installation & Packaging (`packaging/`):**
   - Create systemd user service (`packaging/deckd.service`).
   - Create installation script (`packaging/install.sh`) to install binary into `~/.local/bin/` and configure systemd user unit.

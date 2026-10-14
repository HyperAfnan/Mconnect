# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phase 3 Complete)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless control panel for an Arch Linux laptop via a lightweight Rust daemon (`deckd`).

---

## 🟢 Current State (Phases 1, 2, and 3 Completed ✅)

### 1. Linux Daemon (`linux/deckd`):
- **WebSocket Transport Server (`src/server.rs`):**
  - Tokio asynchronous WebSocket server listening on `0.0.0.0:8765`.
  - Protocol negotiation and authentication via `hello`/`welcome`/`auth_error`.
  - Idempotent pairing confirmation via `pair_request`/`pair_response`.
  - Bidirectional keepalive (`ping`/`pong`) and broadcast channel for live telemetry (`event`).
- **mDNS Service Advertising (`src/discovery.rs`):**
  - Advertises `_deck._tcp.local.` via `mdns-sd`.
  - Clean unregistration verified on `SIGINT` / `SIGTERM`.
- **One-Time QR Pairing Engine (`src/pairing.rs`):**
  - Terminal QR generation (`deckd pair`) and `trusted_devices.toml` management.
- **Resource Footprint:**
  - Idle memory: **4.8 MB RSS** (target was < 20 MB).
  - Binary size: 2.3 MB stripped release build.
  - Tests & Linting: 6/6 unit tests passing, 0 clippy warnings.

### 2. Android Client (`android/`):
- **Persistent WebSocket Client (`dev.desx.connection.DeckConnectionManager`):**
  - OkHttp WebSocket client connecting to `ws://` or `wss://` endpoints.
  - Full wire protocol handling: sends `hello` with client device ID and auth token, decodes `welcome` capabilities, catches `auth_error`.
  - Exponential backoff reconnection engine (1s, 2s, 4s, 8s, up to 30s max).
  - Background keepalive ping/pong every 10 seconds.
- **Service Discovery (`DeckDiscoveryService.kt`):**
  - Android `NsdManager` mDNS scanner with `WifiManager.MulticastLock`.
- **Pairing & Scanner (`PairingScreen.kt` & `PairingManager.kt`):**
  - Live CameraX QR code scanning with fallback manual JSON input.
- **Memory & Compilation:**
  - Tested and assembled with single Gradle worker under 1.5GB RAM cap.

---

## 📝 Recent Changes (Phase 3)
- Added `tokio-tungstenite` and `futures-util` to `linux/deckd`.
- Implemented `linux/deckd/src/protocol.rs` with `WireMessage` envelopes and serializable payloads.
- Implemented `linux/deckd/src/server.rs` with connection lifecycle, authentication verification, and broadcast channels.
- Created `android/app/src/main/java/dev/desx/model/Protocol.kt` with matching data models.
- Created `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt` with state transitions and resilient backoff.
- Integrated connection flow into `MainActivity.kt`.
- Verified compilation and runtime behavior for both Linux daemon and Android app.

---

## 🚀 Immediate Next Steps (Starting Phase 4: Android Control Deck UI & Action Pipeline)
1. **Interactive Control Deck Dashboard (`android/app/src/main/java/dev/desx/ui/DeckScreen.kt`):**
   - Stream-deck style responsive 2x3 or 3x4 grid of customizable action tiles.
   - Live top status bar: Connected machine name, connection indicator, disconnect button.
   - Built-in tiles:
     - Volume Up (`audio_volume_up`)
     - Volume Down (`audio_volume_down`)
     - Mute / Unmute Toggle (`audio_mute_toggle`)
     - Launch Browser (`app_launch_browser`)
     - Launch Terminal (`app_launch_terminal`)
     - Lock Screen (`system_lock`)
   - Tactile feedback: Android HapticFeedback (`HapticFeedbackType.LongPress` / `TextHandleMove`).
   - Visual execution state: idle -> pending -> success/error flash.
2. **Tile Layout Management (`dev.desx.model.DeckTile.kt`):**
   - Save and persist grid configuration locally so button assignments persist across app launches.

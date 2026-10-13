# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phase 2 Complete)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless control panel for an Arch Linux laptop via a lightweight Rust daemon (`deckd`).

---

## 🟢 Current State (Phase 1 & Phase 2 Completed ✅)

### 1. Linux Daemon (`linux/deckd`):
- **mDNS Service Advertising (`src/discovery.rs`):**
  - Advertises `_deck._tcp.local.` via `mdns-sd`.
  - Service metadata: instance name (`archlinux`), port (`8765`), TXT records (`daemon_id`, `version=1`).
  - Clean unregistration verified on `SIGINT` / `SIGTERM`.
- **One-Time QR Pairing Engine (`src/pairing.rs`):**
  - CLI command `deckd pair` generates a high-contrast Unicode terminal QR code containing endpoint, daemon UUID, and short-lived pairing secret.
  - `deckd devices` lists and allows revoking paired devices in `~/.config/deck/trusted_devices.toml`.
- **Verification:**
  - 6/6 unit tests pass (`cargo test`).
  - 0 warnings (`cargo clippy`).
  - Broadcast verified with `avahi-browse -rt _deck._tcp`.
  - Release binary: 2.3 MB.

### 2. Android Client (`android/`):
- **Toolchain & Memory Optimization:**
  - Configured with Gradle 9 and Android Gradle Plugin 9.0.
  - Capped Gradle memory in `gradle.properties` (`-Xmx1536m`, max workers 2) to protect system RAM.
  - Built with Java 21, Kotlin 2.0, Jetpack Compose BOM.
- **LAN Service Discovery (`dev.desx.discovery.DeckDiscoveryService`):**
  - Implements Android `NsdManager` for zero-config mDNS discovery of `_deck._tcp.`.
  - Acquires `WifiManager.MulticastLock` (`desx_mdns_lock`) to prevent Android power-saving from dropping multicast DNS beacons.
  - Emits `StateFlow<List<DiscoveredDeck>>`.
- **QR Code Scanner (`dev.desx.ui.PairingScreen`):**
  - Integrated `CameraX` (Preview + ImageAnalysis) with `ZXing` barcode decoding.
  - Parses and validates `QrPayload` with expiration checks.
  - Includes manual fallback JSON entry for emulators and environments without cameras.
- **Device Credential Persistence (`dev.desx.pairing.PairingManager`):**
  - Stores paired deck UUIDs, friendly names, endpoints, and auth tokens.
  - Generates a persistent unique client phone device UUID.
- **Verification:**
  - Compiled and built cleanly with `./gradlew assembleDebug`.
  - Generated debug APK: `android/app/build/outputs/apk/debug/app-debug.apk` (18 MB).

---

## 📝 Recent Changes
- Implemented `linux/deckd/src/discovery.rs` with `mdns-sd` advertiser.
- Implemented `linux/deckd/src/pairing.rs` with terminal QR generator and `TrustedDevices` persistence.
- Added `deckd pair` and `deckd devices` subcommands to `linux/deckd/src/main.rs`.
- Scaffolded complete Android project under `android/` with Kotlin & Jetpack Compose.
- Implemented `DeckDiscoveryService.kt`, `PairingManager.kt`, `QrPayload.kt`, `DiscoveryScreen.kt`, `PairingScreen.kt`, and `MainActivity.kt`.
- Applied memory constraints (`org.gradle.jvmargs=-Xmx1536m`, `kotlin.daemon.jvm.options=-Xmx512m`, single daemon enforcement) to prevent out-of-memory restarts.
- Assembled Android debug APK and verified live mDNS broadcasting.

---

## 🚀 Immediate Next Steps (Starting Phase 3: Secure Transport & Resilient Reconnection)
1. **Linux Daemon WebSocket Server (`linux/deckd/src/server.rs`):**
   - Add `tokio-tungstenite` and `rustls` (or self-signed TLS certificate generation via `rcgen`).
   - Listen on configured endpoint (`0.0.0.0:8765`).
   - Implement handshake: receive `hello`, validate `auth_token` against `trusted_devices.toml`, reply with `welcome` or reject with `auth_error`.
   - Handle `ping` / `pong` keepalive frames every 10 seconds.
2. **Android WebSocket Client (`android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt`):**
   - Implement OkHttp WebSocket client connecting to `wss://<host>:<port>`.
   - Implement exponential reconnect backoff engine (1s, 2s, 4s, 8s, up to 30s).
   - Re-authenticate automatically across Wi-Fi toggling without needing QR scan.

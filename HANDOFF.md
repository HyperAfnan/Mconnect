# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phase 1 Complete)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless control panel for an Arch Linux laptop via a lightweight Rust daemon (`deckd`).

---

## 🟢 Current State (Phase 1 Completed ✅)
- **Linux Daemon (`linux/deckd`):** Fully implemented, compiles with zero warnings, and all unit tests pass.
- **Configuration Engine (`src/config.rs`):** Automatically initializes and reads `~/.config/deck/config.toml` with default bind address (`0.0.0.0`), port (`8765`), log level (`info`), and approval security settings.
- **Device Identity Engine (`src/identity.rs`):** Generates and persists a stable machine UUID in `~/.config/deck/identity.json` with restricted file permissions (`0600`).
- **CLI & Diagnostics (`src/main.rs`):**
  - `deckd`: Starts background daemon with structured `tracing` logs.
  - `deckd status`: Displays human-readable identity and config parameters.
  - `deckd status --json`: Emits machine-readable identity/config JSON.
  - `deckd check`: Validates configuration syntax and device identity.
- **Resource Footprint Verified:**
  - **Release Binary Size:** 1.7 MB (stripped).
  - **Idle Memory (RSS):** ~4.1 MB (target was < 20 MB).
  - **Shutdown:** Clean, immediate graceful termination on both `SIGINT` (Ctrl+C) and `SIGTERM`.

---

## 📝 Recent Changes
- Initialized Rust crate in `linux/deckd` with `tokio`, `serde`, `toml`, `uuid`, `tracing`, `tracing-subscriber`, `clap`, `dirs`, `hostname`.
- Implemented `linux/deckd/src/config.rs` with unit tests for serialization and fallback machine names.
- Implemented `linux/deckd/src/identity.rs` with persistent UUID generation and Unix 0600 permission hardening.
- Implemented `linux/deckd/src/main.rs` with structured CLI flags, subcommands, and asynchronous Unix signal handling.
- Added `.gitignore` covering Rust target builds and future Android/Gradle artifacts.
- Validated with `cargo test` (3/3 passing), `cargo clippy` (0 warnings), and live process execution.

---

## 🚀 Immediate Next Steps (Starting Phase 2: Network Discovery & QR Pairing)
1. **Linux Daemon mDNS Advertising (`linux/deckd/src/discovery.rs`):**
   - Add `mdns-sd` crate to `deckd`.
   - Advertise service `_deck._tcp.local.` with hostname, port (`8765`), and TXT records (`daemon_id`, `version=1`).
   - Ensure clean unregistration on daemon shutdown.
2. **Terminal QR Code Generation (`linux/deckd/src/pairing.rs`):**
   - Implement `deckd pair` CLI subcommand using `qrcode` crate to render ANSI QR code in the terminal containing endpoint, daemon UUID, and short-lived pairing secret.
3. **Android Client Scaffolding (`android/`):**
   - Scaffold Android Gradle project with Kotlin & Jetpack Compose.
   - Implement `NsdManager` service discovery to find `_deck._tcp.local.` on the local network.

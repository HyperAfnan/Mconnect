# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (v1 5-Phase Roadmap Structuring)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless control panel for an Arch Linux laptop via a lightweight Rust daemon (`deckd`).

---

## 🟢 Current State
- Repository initialized with Git.
- Master plan restructured into **5 distinct phases** in [`docs/plan.md`](docs/plan.md).
- Discovery & Connection specification document created at [`docs/discovery-and-connection.md`](docs/discovery-and-connection.md).
- Initial protocol specification created at [`protocol/v1.md`](protocol/v1.md).
- Guidelines established in [`AGENTS.md`](AGENTS.md).
- [`README.md`](README.md) updated with complete references.

---

## 🗺️ v1 5-Phase Roadmap Summary
1. **Phase 1: Daemon Foundation & Local Identity**
   - Rust Tokio daemon (`linux/deckd`), TOML config (`~/.config/deck/config.toml`), persistent device UUID (`identity.rs`), structured logging, clean signal shutdown, RSS baseline.
2. **Phase 2: Network Discovery & QR Pairing Handshake**
   - mDNS advertiser (`mdns-sd`), Android NSD discovery UI, CLI QR generator (`deckd pair`), camera QR scan, desktop approval, key storage in Android Keystore & `trusted_devices.toml`.
3. **Phase 3: Secure Transport & Resilient Reconnection**
   - Authenticated TLS + WebSocket channel (`protocol/v1.md`), version negotiation, `ping`/`pong` keepalive, exponential reconnect backoff (1s -> 30s max), Wi-Fi drop resilience.
4. **Phase 4: Android Control Deck UI & Action Pipeline**
   - Jetpack Compose tile grid, connection status banner, idempotent command dispatch (`command_id`), haptic feedback, result acks, local layout persistence.
5. **Phase 5: Native Linux Integrations, Metrics & Service Packaging**
   - PipeWire volume & mute control, allowlisted app launcher, live RAM telemetry & alerts, systemd user unit (`deckd.service`), native install script (`packaging/install.sh`).

---

## 📝 Recent Changes
- Restructured `docs/plan.md` to clearly organize the roadmap into 5 sequential phases with explicit "Done when" criteria.
- Updated `HANDOFF.md` to maintain alignment across agent sessions.

---

## 🚀 Immediate Next Steps (Starting Phase 1)
1. **Scaffold Linux Daemon (`linux/deckd`):**
   - Run `cargo init linux/deckd`.
   - Add dependencies in `linux/deckd/Cargo.toml`: `tokio`, `serde`, `toml`, `uuid`, `tracing`, `tracing-subscriber`.
   - Implement `config.rs` to load and create default `~/.config/deck/config.toml`.
   - Implement `identity.rs` to persist/read machine device UUID in `~/.config/deck/identity.json`.
   - Setup `main.rs` with Tokio runtime, tracing logger, and `tokio::signal::ctrl_c()` graceful shutdown.

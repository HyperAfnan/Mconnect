# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Draft 01 Integration)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless control panel for an Arch Linux laptop via a lightweight Rust daemon (`deckd`).

---

## 🟢 Current State
- Repository initialized with Git.
- Master plan saved at [`docs/plan.md`](docs/plan.md).
- Discovery & Connection specification document created at [`docs/discovery-and-connection.md`](docs/discovery-and-connection.md).
- Initial protocol specification created at [`protocol/v1.md`](protocol/v1.md).
- Guidelines established in [`AGENTS.md`](AGENTS.md).
- [`README.md`](README.md) updated with complete references.

---

## 📝 Recent Changes
- Added [`docs/discovery-and-connection.md`](docs/discovery-and-connection.md) documenting Draft 01 (architecture, mDNS, pairing flow, reconnection backoff, and state machines).
- Cleaned up raw CSS export from draft and converted into structured Mermaid architecture & state diagrams.
- Created [`protocol/v1.md`](protocol/v1.md) defining transport, message envelopes (`hello`, `welcome`, `ping`, `pair_request`, `command`, `result`, `event`).
- Committed changes to Git.

---

## 🚀 Immediate Next Steps (Milestone 01)
1. **Initialize Rust Daemon (`linux/deckd`):**
   - Initialize Cargo project with Tokio, `tracing`, `serde`, and `serde_json`.
   - Setup `config.rs` for `~/.config/deck/config.toml`.
   - Setup `identity.rs` for persistent device UUID generation and loading.
   - Setup signal handler for graceful shutdown.
2. **Implement mDNS Discovery (`linux/deckd/src/discovery.rs`):**
   - Integrate `mdns-sd` to advertise `_deck._tcp.local.`.
3. **Android Client Foundation (`android/`):**
   - Initialize Android project structure.
   - Implement `NsdManager` service discovery listener.

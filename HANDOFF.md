# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Initial setup)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless control panel for an Arch Linux laptop via a lightweight Rust daemon (`deckd`).

---

## 🟢 Current State
- Repository initialized with Git.
- Master implementation plan saved at [`docs/plan.md`](docs/plan.md).
- [`README.md`](README.md) and [`AGENTS.md`](AGENTS.md) created.
- Project structure defined according to specification.

---

## 📝 Recent Changes
- Initialized empty Git repository (`git init`).
- Added [`docs/plan.md`](docs/plan.md) with complete 6-milestone implementation plan.
- Added [`README.md`](README.md) introducing `desx`, architecture, and roadmap.
- Added [`AGENTS.md`](AGENTS.md) specifying agent obligations, especially maintaining this `HANDOFF.md` file.
- Created initial [`HANDOFF.md`](HANDOFF.md).

---

## 🚀 Immediate Next Steps (Milestone 01)
1. **Initialize Directory Structure:**
   - `protocol/v1.md` (define initial message envelopes, hello, ping/pong, pairing handshake).
   - `linux/deckd/` (initialize Rust cargo package).
   - `android/` (initialize Android project scaffold).
2. **Implement Milestone 01 (Rust Daemon Skeleton):**
   - Setup `deckd` with Tokio and structured logging (`tracing`).
   - Implement config loading from `~/.config/deck/config.toml`.
   - Generate and persist unique Linux device ID (`identity.rs`).
   - Implement graceful shutdown on `SIGINT`/`SIGTERM`.
3. **Begin Milestone 02:**
   - mDNS service advertisement (`_deck._tcp.local.`).

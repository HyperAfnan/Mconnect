# desx — Linux Control Deck

**desx** is a lightweight, wireless control deck that turns an Android phone into a dedicated physical-style macro and monitoring panel for your Arch Linux desktop/laptop.

The system pairs a native Android application with a minimal, resource-conscious Rust daemon (`deckd`) running in user-space on Arch Linux.

---

## 🚀 Features (v1 Milestone)

- **Zero-Config LAN Discovery:** Automatic mDNS/DNS-SD discovery (`_deck._tcp.local.`).
- **Secure Pairing & Connection:** One-time QR code pairing with explicit confirmation, followed by mutual TLS / authenticated WebSockets.
- **Resource Efficient:** Rust daemon targeting `< 20 MB` idle RSS and near-zero idle CPU without continuous polling.
- **Native Arch Linux Integration:**
  - PipeWire audio controls (volume, mute).
  - Application launching and custom shortcuts.
  - Live memory metrics and alerts.
  - Native user-level systemd service (`systemd --user`).
- **Android App:** Native Kotlin + Jetpack Compose dashboard with configurable action tiles and persistent state.

---

## 📁 Repository Structure

```
desx/
├── android/            # Android client (Kotlin + Jetpack Compose)
│   └── app/
├── linux/              # Linux daemon (Rust + Tokio)
│   └── deckd/
├── protocol/           # Protocol specification (v1.md)
├── packaging/          # systemd unit and installation scripts
├── docs/               # Architecture and roadmap docs (docs/plan.md)
├── AGENTS.md           # Guidelines for AI coding agents
├── HANDOFF.md          # Session handoff & progress state
└── README.md
```

---

## 🛠️ Tech Stack

| Component | Technology |
|---|---|
| **Android App** | Kotlin, Jetpack Compose, Coroutines & Flow |
| **Linux Daemon** | Rust, Tokio |
| **Discovery** | mDNS / DNS-SD |
| **Transport** | Authenticated TLS + WebSockets |
| **Pairing** | QR code token exchange + manual approval |
| **OS Integrations** | PipeWire, D-Bus, systemd user services |
| **Configuration** | TOML (`~/.config/deck/config.toml`) |

---

## 📋 Roadmap & Plan

See the full implementation plan in [`docs/plan.md`](docs/plan.md).

---

## 🤖 Agent Guidelines

AI agents collaborating on this project must follow the guidelines in [`AGENTS.md`](AGENTS.md) and update [`HANDOFF.md`](HANDOFF.md) before concluding each session.

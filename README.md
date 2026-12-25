# MConnect — Linux Control Deck

**MConnect** is a lightweight, wireless control deck that turns an Android phone into a dedicated physical-style macro and monitoring panel for your Arch Linux desktop/laptop.

The system pairs a native Android application with a minimal, resource-conscious Rust daemon (`mconnect`) running in user-space on Arch Linux.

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
MConnect/
├── android/            # Android client (Kotlin + Jetpack Compose)
│   └── app/
├── linux/              # Linux daemon (Rust + Tokio)
│   └── mconnect/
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

## Installation & Release Verification

Linux release tarballs and `SHA256SUMS.txt` are signed with an Ed25519 GPG key. Android APKs are signed with the project release keystore and covered by `SHA256SUMS.txt`.

### Verify Downloaded Release Files

Import the repository public key (`packaging/mconnect-release.asc`, fingerprint `48E7A7B5F7A687E326BA425307A799A546977D88`), then verify the signatures and checksums:

```bash
gpg --import packaging/mconnect-release.asc
gpg --verify SHA256SUMS.txt.asc SHA256SUMS.txt
sha256sum -c SHA256SUMS.txt
```

To verify the Linux tarball directly:

```bash
gpg --verify mconnect-<version>-x86_64-linux.tar.gz.asc mconnect-<version>-x86_64-linux.tar.gz
```

### Install the Prebuilt Linux Daemon

```bash
tar -xzf mconnect-<version>-x86_64-linux.tar.gz
cd mconnect-<version>-x86_64-linux
./install.sh
systemctl --user enable --now mconnect
```

*(Arch AUR `PKGBUILD` verification uses `validpgpkeys` with the `.tar.gz.asc` signature. Fedora/RPM packages will use COPR signing.)*

---

## 📋 Roadmap & Plan

See the full implementation plan in [`docs/plan.md`](docs/plan.md).

The plan is historical; current behaviour, gaps, and subsystem detail live in the documentation set below.

---

## 📚 Documentation

Start at [`docs/README.md`](docs/README.md) for the full index and reading paths.

| I want to… | Read |
|---|---|
| Install, upgrade, or recover the daemon | [`docs/operations.md`](docs/operations.md) |
| Fix a problem | [`docs/troubleshooting.md`](docs/troubleshooting.md) |
| Understand the system | [`docs/architecture.md`](docs/architecture.md) |
| Work on the daemon / app | [`docs/daemon.md`](docs/daemon.md), [`docs/android-app.md`](docs/android-app.md) |
| Understand the mic and recording pipeline | [`docs/audio.md`](docs/audio.md) |
| Write another client | [`protocol/v1.md`](protocol/v1.md) |
| Know what is not implemented / secure yet | [`docs/limitations.md`](docs/limitations.md), [`docs/security.md`](docs/security.md) |

---

## 🤖 Agent Guidelines

AI agents collaborating on this project must follow the guidelines in [`AGENTS.md`](AGENTS.md) and update [`HANDOFF.md`](HANDOFF.md) before concluding each session.

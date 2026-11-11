# Development Guide

| | |
|---|---|
| **Audience** | Contributors, system developers |
| **Status** | Implemented & Live Verified |
| **Verified against** | `29bb5ce` + working tree, 2026-11-11 |
| **Source of truth** | `AGENTS.md`, `android/app/build.gradle.kts`, `linux/deckd/Cargo.toml`, `dux-plugin/plugin.json` |

This document details the toolchain requirements, repository structure, build instructions, test workflows, and coding conventions across the three MConnect tiers.

---

## 1. Toolchain Requirements

| Component | Minimum Version | Notes |
|---|---|---|
| **Rust** | 1.85+ (Edition 2024) | Required for `deckd` daemon. Uses Tokio, ThinLTO, and stripped symbols. |
| **Android SDK / JDK** | JDK 17, SDK 34 (UpsideDownCake) | `minSdk 26` (Android 8.0), `targetSdk 34` (Android 14). Uses Kotlin 2.0 Compose compiler. |
| **Gradle** | 8.7+ (Wrapper included) | Configured in `android/gradle/libs.versions.toml`. |
| **Dux Shell / Qt** | DMS 2.1.0+, Qt 6.6+ | Quickshell QML runtime for `dux-plugin/`. |
| **Arch Linux Tools** | Linux 6.6+, PipeWire 1.0+, V4L2loopback | `wireplumber`, `pactl`, `wl-clipboard`, `v4l2loopback`. |

---

## 2. Repository Layout

```
MConnect/
├── android/             Android application (Kotlin + Jetpack Compose M3)
├── linux/deckd/         Arch Linux control daemon (Rust + Tokio)
├── dux-plugin/          Dux Modular Shell plugin (QML + Quickshell)
├── protocol/v1.md       Normative wire protocol specification
├── docs/                Production-grade architecture, guides, and ADRs
├── packaging/           systemd unit file (`deckd.service`) and installer scripts
├── AGENTS.md            AI agent and developer workflow rules
└── HANDOFF.md           Continuous rolling session handoff log
```

---

## 3. Build & Deployment Instructions

### Linux Daemon (`deckd`)

```bash
cd linux/deckd

# Debug build
cargo build

# Optimized release build (ThinLTO, stripped symbols)
cargo build --release

# Install to user local bin and restart service
systemctl --user stop deckd.service
cp target/release/deckd ~/.local/bin/deckd
systemctl --user start deckd.service
```

### Android Application (`dev.desx`)

```bash
cd android

# Build debug APK
./gradlew assembleDebug

# Install on connected device via adb
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Dux Shell Plugin (`dux-plugin`)

```bash
# Symlink development folder into DMS plugin directory
mkdir -p ~/.config/dms/plugins
ln -sfn ~/Projects/bhang-bhosda/dux-plugin ~/.config/dms/plugins/mconnect

# Hot-reload plugin without restarting the shell
dms ipc call plugins reload mconnect

# Check plugin status
dms ipc call plugins status mconnect
```

---

## 4. Testing & Verification

### Daemon Unit Tests (`cargo test`)

The Rust test suite contains **44 unit tests** covering audio routing algorithms, camera detection, clipboard hashing, jitter buffer fragment reassembly, Discord frame classification, and atomic runtime state:

```bash
cd linux/deckd
cargo test
```

### Android Unit Tests

```bash
cd android
./gradlew testDebugUnitTest
```

### End-to-End Live Sanity Test

1. Verify daemon is active:
   ```bash
   systemctl --user status deckd.service
   cat /run/user/$(id -u)/deckd-state.json | jq .
   ```
2. Verify Control Center integration:
   ```bash
   dms ipc call control-center openWith plugin_mconnect
   ```
3. Connect Android phone over Wi-Fi and verify:
   - Top bar displays green status pill and device name.
   - Control Center tile reflects `Connected`.
   - RAM telemetry graph updates every 3 seconds.

---

## 5. Architectural & Coding Conventions

1. **Strict Action Allowlisting:** Never expose arbitrary shell command execution over the wire. Actions must be strictly mapped to safe, validated handler functions in `actions/`.
2. **Protocol Schema Synchronization:** Any wire protocol modification requires updating all 4 locations:
   - `protocol/v1.md` (Normative specification)
   - `docs/protocol.md` (Catalogue documentation)
   - `linux/deckd/src/protocol.rs` and `actions/mod.rs` (Daemon structs)
   - `android/app/src/main/java/dev/desx/model/Protocol.kt` (Android models)
3. **Zero-Polling Policy:** The desktop shell and UI components must never poll files or sockets in a timer loop. Use kernel inotify events (`Quickshell.Io.FileView`) and D-Bus signals.
4. **Clean Resource Cleanup:** When an audio stream, camera session, or client connection disconnects, all allocated resources (`pacat` processes, `/dev/video10` handles, Unix sockets) must be cleaned up immediately.
5. **Session-Scoped Android State:** Any state that must survive Activity rotation or backgrounding must live in `DeckSession` (application scope) and be bound to `DeckService` (foreground service).

---

## 6. Maintenance & Contributor Rules (`AGENTS.md`)

- Always read `HANDOFF.md` before starting work to understand current system state.
- Keep diffs clean and atomic; do not reformat unrelated files.
- Always run `cargo test` and verify compilation before completing changes.
- Always update `HANDOFF.md` before concluding any session.

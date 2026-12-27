# Development Guide

| | |
|---|---|
| **Audience** | Contributors, system developers |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep, 2026-12-28 |
| **Source of truth** | `AGENTS.md`, `android/app/build.gradle.kts`, `linux/mconnect/Cargo.toml`, `dux-plugin/plugin.json` |

This document details the toolchain requirements, repository structure, build instructions, test workflows, and coding conventions across the three MConnect tiers.

---

## 1. Toolchain Requirements

| Component | Minimum Version | Notes |
|---|---|---|
| **Rust** | 1.85+ (Edition 2024) | Required for `mconnect` daemon. Uses Tokio, ThinLTO, and stripped symbols. Requires `libpipewire-0.3` headers and `clang` at build time (`pipewire-rs` bindgen). |
| **Android SDK / JDK** | JDK 17, SDK 36 | `minSdk 26` (Android 8.0), `targetSdk 36` (Android 16), edge-to-edge enabled. Uses Kotlin 2.0 Compose compiler. |
| **Gradle** | 9.4.1 (Wrapper included) | Configured in `android/gradle/libs.versions.toml`; run `./gradlew`. |
| **Dux Shell / Qt** | DMS 2.2.0+, Qt 6.6+ | Quickshell QML runtime for `dux-plugin/`. |
| **Arch Linux Tools** | Linux 6.6+, PipeWire 1.0+, V4L2loopback | `wireplumber`, `pactl`, `wl-clipboard`, `v4l2loopback`. |

---

## 2. Repository Layout

```
MConnect/
├── android/             Android application (Kotlin + Jetpack Compose M3)
├── linux/mconnect/      Arch Linux control daemon (Rust + Tokio)
├── dux-plugin/          Dux Modular Shell plugin (QML + Quickshell)
├── protocol/            Wire protocol specification (`v2.md` current, `v1.md` legacy)
├── docs/                Production-grade architecture, guides, and ADRs
├── packaging/           systemd unit, PipeWire config, installer, GPG key, `aur/` PKGBUILD
├── AGENTS.md            AI agent and developer workflow rules
└── HANDOFF.md           Continuous rolling session handoff log
```

---

## 3. Build & Deployment Instructions

### Linux Daemon (`mconnect`)

```bash
cd linux/mconnect

# Debug build
cargo build

# Optimized release build (ThinLTO, stripped symbols)
cargo build --release

# Install to user local bin and restart service
systemctl --user stop mconnect.service
cp target/release/mconnect ~/.local/bin/mconnect
systemctl --user start mconnect.service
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
ln -sfn /path/to/MConnect/dux-plugin ~/.config/dms/plugins/mconnect

# Hot-reload plugin without restarting the shell
dms ipc call plugins reload mconnect

# Check plugin status
dms ipc call plugins status mconnect
```

---

## 4. Testing & Verification

### Daemon & Android Unit Tests

The Rust test suite (**180 tests**, 1 ignored live-PipeWire hardware test) covers protocol serialization, audio routing and bridge algorithms, camera validation, clipboard echo hashing and image chunks, jitter buffer reassembly, Discord frame classification, mTLS/control-socket integration, and atomic runtime state:

```bash
cargo test --manifest-path linux/mconnect/Cargo.toml --locked
```

The Android JVM suite (**123 tests** across 26 test classes) covers clipboard transfers, pairing storage, policy helpers, temporary developer mode, audio/Opus helpers, themes, and the in-app updater:

```bash
JAVA_HOME=/usr/lib/jvm/java-17-openjdk ./android/gradlew -p android testDebugUnitTest --no-daemon
```

### Releases

Pushing a `vMAJOR.MINOR.PATCH` tag triggers `.github/workflows/release.yml`: it builds the Linux
x86_64 tarball, the signed Android release APK, and the Dux plugin tarball; generates and GPG-signs
`SHA256SUMS.txt`; publishes the GitHub Release; and publishes `mconnect-bin` to the AUR for stable
(non-hyphen) tags. A manual `workflow_dispatch` with `test_gpg_signing: true` performs the build and
signing dry-run without publishing.

### End-to-End Live Sanity Test

1. Verify daemon is active:
   ```bash
   systemctl --user status mconnect.service
   cat /run/user/$(id -u)/mconnect-state.json | jq .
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
2. **Protocol Schema Synchronization:** Any wire protocol modification requires updating:
   - `protocol/v2.md` (Normative specification; `protocol/v1.md` is legacy)
   - `linux/mconnect/src/protocol.rs` and `actions/mod.rs` (Daemon structs)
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

# Testing & Quality Assurance

| | |
|---|---|
| **Audience** | Contributors, QA engineers |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep + 180 Rust / 123 Android tests + live hardware, 2026-12-28 |
| **Source of truth** | `linux/mconnect/src/**/*.rs`, `dux-plugin/`, `android/` |

This document defines the testing strategy, test execution instructions, and manual QA matrices across the Arch Linux daemon, Android client, and Dux Modular Shell plugin.

---

## 1. Test Pyramid & Coverage

| Layer | Subsystem | Test Harness | Status & Scope |
|---|---|---|---|
| **Rust Unit Tests** | `linux/mconnect` | `cargo test --locked` | **180 tests passing** (1 ignored live-PipeWire test): protocol, mTLS/control-socket integration, jitter buffer, audio routing/bridge, camera validation, clipboard hashing/images, Discord VC tracker, discovery beacons, config, atomic runtime state. |
| **Dux Plugin Integration** | `dux-plugin` | `dms ipc` | Verified live with DMS 2.2+ runtime: inotify file watch, Control Center tile display, detail drawer expansion, dynamic QR rendering. |
| **Android Unit Tests** | `android/` | `./gradlew testDebugUnitTest` | **123 tests / 26 classes**: clipboard transfers, pairing storage, policy helpers, temporary developer mode, audio/Opus helpers, themes, protocol serialization, and the in-app updater. |
| **End-to-End Hardware QA** | Full Stack | Live Matrix | Verified against realme RMX3868, Samsung SM-X200 + Arch Linux desktop. |

---

## 2. Executing Automated Tests

### Rust Daemon (`linux/mconnect`)

Run the complete Rust test suite:

```bash
cd linux/mconnect
cargo test
```

Targeted test execution:

```bash
# Safe, pure hermetic tests
cargo test jitter_buffer          # Buffer boundary bounds, silence frames, deadlock stress
cargo test classify_frame         # Wire-prefix routing (Opus vs PCM)
cargo test test_runtime_state     # Atomic file publishing transitions
cargo test test_clipboard         # Echo suppression hash calculations
cargo test test_camera            # V4L2 virtual camera detection
cargo test test_audio_router      # Bluetooth / USB / wired sink selection algorithms
```

### Dux Shell Plugin Integration Tests

```bash
# 1. Hot reload plugin
dms ipc call plugins reload mconnect

# 2. Check loaded state
dms ipc call plugins status mconnect

# 3. Open Control Center with MConnect detail view
dms ipc call control-center openWith plugin_mconnect

# 4. Toggle Control Center
dms ipc call control-center toggle
```

---

## 3. Comprehensive Manual QA Matrix

### A. Connectivity & Discovery

| Scenario | Steps | Expected Result |
|---|---|---|
| **mDNS Auto-Discovery** | Start daemon, open app | Desktop appears in Discovery list with friendly hostname and port. |
| **QR Code Pairing (mTLS)** | Tap "Pair Phone" in Dux Control Center, scan with phone | Token validated, client-certificate SHA-256 fingerprint stored in `trusted_devices.toml`, modal auto-dismisses. |
| **Missing Client Cert** | Connect with a pre-v2 client or a client without a Keystore key | Rejected with `auth_error(CLIENT_CERT_REQUIRED)`. |
| **Daemon Reconnection** | Restart `mconnect.service` while phone is connected | Phone automatically reconnects within 1–2 seconds. |
| **Client Revocation** | Click Revoke in Dux Paired Devices sheet | Phone is disconnected immediately (`REVOKED`) and rejected on reconnect. |

### B. Virtual Camera (`/dev/video10`)

| Scenario | Steps | Expected Result |
|---|---|---|
| **Stream Initialization** | Toggle **Camera** tile on Android `ControlScreen` | Daemon ingests stream on port 8766; `/dev/video10` opens; Dux bar displays 📷 badge. |
| **Desktop Ingest** | Open OBS Studio / Discord / `ffplay` | Video feed displays at 1080p 30 FPS without tearing. |
| **Client Disconnect** | Close Android app | Stream worker aborts; `/dev/video10` cleanly closed; runtime state updates. |

### C. Clipboard Synchronization

| Scenario | Steps | Expected Result |
|---|---|---|
| **Desktop -> Phone** | Copy text on Arch Linux (`echo "Test" \| wl-copy`) | Phone receives snippet instantly; displayed in `ControlScreen` **Clipboard** card. |
| **Phone -> Desktop** | Tap **Clipboard** tile (or `Settings → Clipboard → Push`) on phone | Linux clipboard (`wl-paste`) updates with phone text. |
| **Echo Suppression** | Trigger rapid copy on both sides | Echo suppression drops identical hashes; no infinite copy loop. |

### D. Audio Routing & Phone Microphone

| Scenario | Steps | Expected Result |
|---|---|---|
| **Discord Call Ingest** | Join Discord voice channel, unmute phone mic | PipeWire `desx_mic` source activates; 48kHz audio streams with <100ms latency. |
| **Background Mic** | Lock phone screen while streaming mic | `DeckService` keeps stream active; ongoing notification visible. |
| **Audio Routing** | Plug in USB / Bluetooth headphones | Desktop audio sinks auto-route based on priority (PipeWire event-driven). |

### E. Android UI, Theme & Updater

| Scenario | Steps | Expected Result |
|---|---|---|
| **Theme Presets** | Settings → Theme → pick Ocean/Forest; restart app | Theme applies immediately and persists (`desx_theme_prefs`); picking a preset turns wallpaper colors off. |
| **Updater Check (no releases / offline)** | Settings → Updates → Check for updates | Shows "No releases published yet" on an empty release list, or an error state when offline; no crash. |
| **Updater Download/Install** | Publish a newer release, enable "Install updates automatically" or tap Install | Signed APK downloads, SHA-256 matches `SHA256SUMS.txt`, then Android's installer opens (user confirms). |

---

## 4. Performance & Resource Budgets

| Metric | Target Budget | Observed Production Value | Measurement Method |
|---|---|---|---|
| **Daemon Idle RSS** | < 20 MB | **~14 MB – 16.5 MB** | `ps -o rss= -p $(pgrep -x mconnect)` |
| **Daemon Idle CPU** | < 0.1% | **0.0%** | `pidstat -p $(pgrep -x mconnect) 1 5` |
| **Mic Latency** | < 120 ms | **60 ms – 90 ms** | `pw-top` + jitter buffer telemetry |
| **Video Latency** | < 150 ms | **70 ms – 110 ms** | OBS frame timestamps |
| **Shell Memory Impact** | Negligible | Inotify event-driven, zero polling | `dms` memory profiler |

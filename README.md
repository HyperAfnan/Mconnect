<p align="center">
  <img src="dux-plugin/assets/icon.svg" alt="MConnect logo" width="72" height="72">
</p>

<h1 align="center">MConnect</h1>

<p align="center">
  Turn an Android phone into a local-network control deck, wireless microphone, virtual webcam, and notification mirror for Arch Linux.
</p>

<p align="center">
  <a href="https://github.com/HyperAfnan/Mconnect/releases/latest"><img src="https://img.shields.io/github/v/release/HyperAfnan/Mconnect?label=release&color=0C2B47" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/license-GPL--3.0--only-0C2B47" alt="License: GPL-3.0-only">
  <img src="https://img.shields.io/badge/Android-8.0%2B-7DD0FA" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Arch%20Linux-x86__64-1793D1" alt="Arch Linux x86_64">
</p>

<table width="100%">
  <thead>
    <tr>
      <th align="center">Android App (Control)</th>
      <th align="center">Android App (Home)</th>
      <th align="center">Android App (Settings)</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td align="center" width="33%">
        <img src="docs/assets/android-control.png" alt="MConnect Android Control screen with 5x2 quick tile grid, clipboard, and inline High RAM tasks" width="240">
      </td>
      <td align="center" width="33%">
        <img src="docs/assets/android-home.png" alt="MConnect Android Home screen with saved and nearby devices" width="240">
      </td>
      <td align="center" width="33%">
        <img src="docs/assets/android-settings.png" alt="MConnect Android Settings screen" width="240">
      </td>
    </tr>
  </tbody>
</table>

<table width="100%">
  <thead>
    <tr>
      <th align="center">DMS Control Center</th>
      <th align="center">DMS MConnect Expanded Panel</th>
    </tr>
  </thead>
  <tbody>
    <tr>
      <td align="center" width="50%">
        <picture>
          <source media="(prefers-color-scheme: dark)" srcset="docs/assets/dms-control-center-dark.png">
          <img src="docs/assets/dms-control-center-light.png" alt="MConnect tile inside Dux Modular Shell Control Center" width="380">
        </picture>
      </td>
      <td align="center" width="50%">
        <picture>
          <source media="(prefers-color-scheme: dark)" srcset="docs/assets/dms-expanded-dark.png">
          <img src="docs/assets/dms-expanded-light.png" alt="Expanded MConnect control panel inside Dux Modular Shell" width="380">
        </picture>
      </td>
    </tr>
  </tbody>
</table>
<p align="center">
  <sub>Dux Modular Shell (DMS) screenshots automatically switch between light and dark to match your GitHub theme. The Android app uses a dark Material 3 theme only (Lavender, Ocean, and Forest presets, or Material You wallpaper colors on Android 12+).</sub>
</p>

---

## Status

MConnect is at **v1.0.0**. The Linux daemon (`mconnect`), Android app (`android/`), and Dux Modular Shell plugin (`dux-plugin/`) are usable on a local network, while remaining known limitations and follow-up work are tracked in [GitHub Issues](https://github.com/HyperAfnan/Mconnect/issues) and [`docs/limitations.md`](docs/limitations.md).

---

## Features

| Area | What It Does | Details |
| --- | --- | --- |
| Quick controls | 5×2 toggle & action tile grid (mic, camera, screen share, record, clipboard, audio bridge, wireless debug, volume, mute) | [`docs/features/macro-tiles.md`](docs/features/macro-tiles.md) |
| Phone microphone | Low-latency 48 kHz Opus streaming into a PipeWire virtual mic (`desx_mic`) | [`docs/audio.md`](docs/audio.md) |
| Discord VC recording | Segmented recording triggered by Discord voice state, stitched into `Recordings/MConnect/` | [`docs/features/discord-recording.md`](docs/features/discord-recording.md) |
| Virtual webcam | Stream the phone camera into a `/dev/video*` `v4l2loopback` device via `ffmpeg` | [`docs/features/camera.md`](docs/features/camera.md) |
| Wireless ADB & screen share | Enable/connect Wireless Debugging remotely and launch `scrcpy` from phone or desktop | [`protocol/v2.md`](protocol/v2.md) |
| Clipboard sync | Two-way clipboard sync with echo suppression and sensitive-content filtering | [`docs/features/clipboard.md`](docs/features/clipboard.md) |
| Notification mirroring | Forward phone notifications over D-Bus with app filters, dismiss, and mute actions | [`docs/features/notifications.md`](docs/features/notifications.md) |
| Audio output routing | Auto-switch output sink when Bluetooth, wired, or USB headphones connect | [`docs/features/audio-routing.md`](docs/features/audio-routing.md) |
| OBS Studio remote | Query and control OBS over WebSocket | [`docs/features/obs-studio.md`](docs/features/obs-studio.md) |
| Telemetry & processes | Live host RAM usage and top-process viewer with terminate action | [`docs/features/telemetry.md`](docs/features/telemetry.md), [`docs/features/process-manager.md`](docs/features/process-manager.md) |
| Discovery & QR pairing | mDNS discovery (`_deck._tcp.local.`), one-time QR pairing, and explicit desktop approval | [`docs/connectivity.md`](docs/connectivity.md) |
| Dux Modular Shell plugin | DankBar pill, Control Center quick tile, pairing modal, and device manager | [`dux-plugin/README.md`](dux-plugin/README.md) |

---

## How It Works

```mermaid
flowchart LR
    Phone["Android App (Kotlin / Compose)"]
    Daemon["mconnect Daemon (Rust / Tokio)"]
    Plugin["Dux Shell Plugin (QML)"]

    Phone <-->|"mDNS discovery + TLS/WSS"| Daemon
    Daemon <-->|"mconnect-state.json + CLI"| Plugin

    Daemon --> PipeWire["PipeWire / WirePlumber"]
    Daemon --> V4L2["v4l2loopback / ffmpeg"]
    Daemon --> DBus["D-Bus Notifications"]
    Daemon --> Scrcpy["scrcpy / adb"]
    Daemon --> OBS["OBS WebSocket"]
```

No cloud account or external relay is used. Everything runs on your local network.

---

## Prerequisites

**Linux (Arch Linux target):**
- Required: `pipewire`, `pipewire-pulse`, `wireplumber`, `dbus`, `systemd` (user session), `libnotify`, `which`
- Optional (per feature): `wl-clipboard` (Wayland clipboard), `xclip` (X11 fallback), `scrcpy` (screen sharing), `android-tools` (wireless ADB), `ffmpeg` and `v4l2loopback-dkms` (virtual webcam), `alsa-utils` (ALSA volume fallback), `niri` (Discord voice-state detection), `dms` (Dux Modular Shell plugin)

**Android:**
- Android 8.0+ (`minSdk 26`, `targetSdk 36`)

---

## Installation & Quick Start

### 1. Linux Daemon (`mconnect`)

**Arch Linux (AUR):**

```bash
yay -S mconnect-bin
# or: paru -S mconnect-bin
systemctl --user enable --now mconnect.service
```

**Prebuilt Release Tarball:**

```bash
tar -xzf mconnect-<version>-x86_64-linux.tar.gz
cd mconnect-<version>-x86_64-linux
./install.sh
systemctl --user enable --now mconnect.service
```

**Build from Source (requires Rust toolchain):**

```bash
./packaging/install.sh
systemctl --user enable --now mconnect.service
```

### 2. Android App

Install the signed APK from the [latest GitHub Release](https://github.com/HyperAfnan/Mconnect/releases/latest) artifact (`mconnect-<version>.apk`). To build locally with JDK 17 instead:

```bash
cd android
./gradlew assembleDebug
```

### 3. Dux Modular Shell Plugin (Optional)

Install **MConnect** from the Dux plugin registry (it will be listed there very soon). For local development or a manual install, see [`dux-plugin/README.md`](dux-plugin/README.md) for symlink installation and hot-reloading; registry metadata lives at [`dux-plugin/hyperafnan-mconnect.json`](dux-plugin/hyperafnan-mconnect.json).

### 4. First-Time Pairing

```bash
mconnect pair
```

Open MConnect on Android, scan the QR code, and approve the device on your desktop. To inspect live status or logs:

```bash
mconnect status --json
journalctl --user -u mconnect -f
```

---

## Security Model

- Transport uses mandatory mutual TLS over WebSockets (`mconnect/2.0`): the Android app pins the daemon's SHA-256 certificate fingerprint and presents a device-bound ECDSA P-256 client certificate stored in Android Keystore. The daemon stores only `client_cert_fingerprint_sha256` entries in `trusted_devices.toml` (`0600`) with no static bearer tokens.
- Pairing uses a short-lived single-use QR token plus explicit desktop approval; a paired device can be revoked immediately with `mconnect devices --revoke <id>`.
- No raw shell commands are exposed over the wire; remote actions are allowlisted and pre-auth connections are bounded.
- See [`docs/security.md`](docs/security.md) for the full threat model and controls.

---

## Repository Structure

```text
MConnect/
├── android/            # Android app (Kotlin, Jetpack Compose, Material 3)
├── linux/mconnect/     # Linux daemon & CLI (Rust, Tokio)
├── dux-plugin/         # Dux Modular Shell plugin (QML / Quickshell)
├── packaging/          # systemd unit, PipeWire config, installer, GPG public key
│   └── aur/            # AUR mconnect-bin PKGBUILD & install script
├── protocol/           # Wire protocol specification (v2.md current, v1.md legacy)
├── docs/               # Documentation and README screenshot assets
├── .github/workflows/  # CI tests and signed release workflows
├── AGENTS.md           # Guidelines for AI coding agents
├── HANDOFF.md          # Session handoff log
└── LICENSE             # GNU GPL v3.0
```

---

## Documentation

Start at [`docs/README.md`](docs/README.md) for the full index.

| Goal | Document |
| --- | --- |
| Install, upgrade, or recover the daemon | [`docs/operations.md`](docs/operations.md) |
| Debug a connection or audio issue | [`docs/troubleshooting.md`](docs/troubleshooting.md) |
| Understand the architecture | [`docs/architecture.md`](docs/architecture.md) |
| Work on the daemon or Android app | [`docs/daemon.md`](docs/daemon.md), [`docs/android-app.md`](docs/android-app.md) |
| Implement another client | [`protocol/v2.md`](protocol/v2.md) |
| Check known limits and security notes | [`docs/limitations.md`](docs/limitations.md), [`docs/security.md`](docs/security.md) |

---

## Contributing & License

Bug reports, documentation fixes, and feature work are tracked in [GitHub Issues](https://github.com/HyperAfnan/Mconnect/issues). AI coding agents working in this repository must follow [`AGENTS.md`](AGENTS.md) and update [`HANDOFF.md`](HANDOFF.md).

Licensed under the **GNU General Public License v3.0 only** ([`LICENSE`](LICENSE)).

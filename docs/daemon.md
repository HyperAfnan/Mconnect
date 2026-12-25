# Linux Daemon (`mconnect`)

| | |
|---|---|
| **Audience** | Contributors, system operators |
| **Status** | Implemented & Live Verified |
| **Verified against** | `29bb5ce` + Arch Linux (Linux 6.17-arch), 2026-11-11 |
| **Source of truth** | `linux/mconnect/src/`, `linux/mconnect/Cargo.toml`, `packaging/mconnect.service` |

`mconnect` is an asynchronous, single-process Rust/Tokio daemon engineered specifically for Arch Linux. It handles device discovery, cryptographic pairing, persistent WebSocket communication, PipeWire audio routing, virtual webcam frame ingest, clipboard synchronization, and desktop notifications. It runs as an unprivileged systemd user service with an ultra-low memory footprint (~1.2MB–7.9MB RSS).

---

## 1. Crate Layout

```
linux/mconnect/
├── Cargo.toml            Rust 2024 edition, ThinLTO, codegen-units=4, stripped
└── src/
    ├── main.rs           CLI entry point, task supervision, graceful signal shutdown
    ├── config.rs         TOML configuration load/create (~/.config/deck/config.toml)
    ├── identity.rs       Persistent daemon UUID and hostname (identity.json, 0600)
    ├── pairing.rs        Pairing session token generation, QR render, trusted devices
    ├── discovery.rs      mDNS service advertisement & UDP broadcast discovery beacon
    ├── server.rs         WebSocket listener (:8765), authentication, command dispatch
    ├── protocol.rs       Strongly-typed wire protocol messages and payload serializers
    ├── runtime_state.rs  Atomic state publisher ($XDG_RUNTIME_DIR/mconnect-state.json)
    └── actions/
        ├── mod.rs        Allowlist dispatcher & command execution routing
        ├── apps.rs       Application launch, session lock (loginctl), terminal spawns
        ├── audio.rs      PipeWire / PulseAudio volume & mute (wpctl, pactl)
        ├── audio_router.rs Auto-routing worker (Bluetooth > USB > 3.5mm jack)
        ├── camera.rs     V4L2 virtual camera ingest (/dev/video10) on port 8766
        ├── clipboard.rs  Wayland wl-paste supervisor & Unix domain socket listener
        ├── discord.rs    Discord VC detection, 48kHz Opus mic feeder, call recorder
        ├── jitter_buffer.rs Single-mutex adaptive PCM jitter buffer
        ├── metrics.rs    RAM telemetry broadcaster (/proc/meminfo)
        ├── notifications.rs Desktop notification mirror & D-Bus action dispatcher
        ├── obs.rs        OBS Studio WebSocket v5 client
        └── processes.rs  Guarded /proc process scan and signal dispatcher
```

---

## 2. Daemon Startup Sequence

Executed in `main.rs`:

```mermaid
sequenceDiagram
    participant OS as systemd / Shell
    participant Main as main.rs
    participant State as runtime_state.rs
    participant Net as WebSocket & Video Sockets
    participant Workers as Background Workers

    OS->>Main: Execute mconnect
    Main->>Main: Load config.toml & identity.json (0600)
    Main->>State: Initialize $XDG_RUNTIME_DIR/mconnect-state.json
    Main->>Net: Bind WebSocket listener (0.0.0.0:8765)
    Main->>Workers: Spawn Metrics (3s) & Audio Router (5s)
    Main->>Workers: Spawn Notification Router (D-Bus)
    Main->>Workers: Spawn Clipboard Supervisor (mconnect-clipboard.sock)
    Main->>Net: Start mDNS advertisement (_deck._tcp.local.) & UDP beacon
    Main->>OS: Listen for SIGINT / SIGTERM
    Note over Main: Server Accept Loop Active
```

When receiving `SIGINT` or `SIGTERM`:
1. Background tasks (`metrics`, `audio_router`, `clipboard`, `udp_beacon`) are aborted.
2. The mDNS service registration is cleanly withdrawn.
3. `runtime_state::cleanup_runtime_state()` marks `running: false` and flushes `$XDG_RUNTIME_DIR/mconnect-state.json`.
4. Process exits with code 0.

---

## 3. CLI Command Reference

`mconnect` provides a comprehensive command-line interface powered by `clap`:

| Command | Flags | Description |
|---|---|---|
| `mconnect` | (none) | Starts the long-running daemon service. |
| `mconnect status` | `[--json]` | Prints daemon UUID, friendly name, bind address, ports, and connected/paired client counts. |
| `mconnect check` | (none) | Validates configuration integrity and file system permissions. |
| `mconnect pair` | `[--json] [--endpoint HOST:PORT] [--timeout SECS]` | Generates a 60-second pairing session token. In text mode, renders an ASCII QR in terminal. With `--json`, outputs raw JSON for shell scripts / QML modals. |
| `mconnect devices` | `[--json] [--revoke DEVICE_ID]` | Lists paired devices stored in `trusted_devices.toml`. `--revoke` invalidates a specific client UUID. |
| `mconnect clip-hook` | (internal) | Internal hook spawned by `wl-paste --watch` to inject clipboard selections into `mconnect-clipboard.sock`. |

---

## 4. Atomic Runtime State Publishing

To support zero-polling desktop shell integration (such as the native Dux Modular Shell plugin), `linux/mconnect/src/runtime_state.rs` publishes daemon state atomically via write-and-rename:

- **Target Path:** `$XDG_RUNTIME_DIR/mconnect-state.json` (typically `/run/user/1000/mconnect-state.json`).
- **Atomic Semantics:** Data is written to `mconnect-state.json.tmp.<pid>` and renamed via `std::fs::rename`, ensuring readers never observe partial writes or broken JSON.
- **Triggers:**
  - Client authentication and disconnection.
  - Virtual camera stream start / stop.
  - Phone microphone stream start / stop.
  - New clipboard text copied.
  - Device pairing or revocation.
  - Daemon startup and shutdown.

---

## 5. Storage & File System Layout

| Path | Format | Permissions | Purpose |
|---|---|---|---|
| `~/.config/deck/config.toml` | TOML | `0644` | User daemon configuration. |
| `~/.config/deck/identity.json` | JSON | `0600` | Persistent daemon UUID and hostname. |
| `~/.config/deck/trusted_devices.toml` | TOML | `0600` | Authorized client device IDs and bearer tokens. |
| `~/.config/deck/active_pairing.json` | JSON | `0600` | Ephemeral pairing token payload (deleted after 60s). |
| `/run/user/<uid>/mconnect-state.json` | JSON | `0644` | Live runtime state for shell widgets and tools. |
| `/run/user/<uid>/mconnect-clipboard.sock` | Socket | `0600` | Fast Unix domain socket for `wl-paste` events. |
| `/tmp/desx_recordings/<session>/` | Opus files | `0700` | Audio recording segments awaiting client sync. |

---

## 6. Background Workers & Cadence

| Worker | Frequency | Resource Impact | Description |
|---|---|---|---|
| **Metrics Broadcaster** | 3 seconds | Minimal (<0.1% CPU) | Reads `/proc/meminfo`, queries OBS WebSocket, and broadcasts telemetry to connected phones. Suspends when no client is connected. |
| **Audio Router** | 5 seconds | Low | Detects Bluetooth, USB, and 3.5mm audio endpoints via PipeWire `pactl` and auto-routes system default sink. |
| **Mic Feeder** | 20 ms | Realtime | Pops decoded 48kHz PCM frames from jitter buffer and pipes them directly to `pacat` stdin. |
| **Clipboard Supervisor** | Event-driven | Zero idle CPU | Supervises `wl-paste --watch` and forwards clipboard text with SHA-256 echo suppression. |
| **Notification Listener** | Event-driven | Zero idle CPU | Watches D-Bus `org.freedesktop.Notifications` signals to mirror dismissals and reply actions. |

---

## 7. Systemd Service Deployment

`packaging/mconnect.service`:

```ini
[Unit]
Description=MConnect Linux Control Deck Daemon
After=default.target network.target pipewire.service
Wants=pipewire.service
StartLimitIntervalSec=0

[Service]
Type=simple
ExecStart=%h/.local/bin/mconnect
Restart=always
RestartSec=2
Environment=RUST_LOG=info
Slice=app.slice

[Install]
WantedBy=default.target
```

Enable and start user service:
```bash
systemctl --user enable --now mconnect.service
```

Enable user lingering to ensure the daemon stays active across terminal sessions:
```bash
loginctl enable-linger $USER
```

---

## 8. Failure Modes

| Symptom | Cause | Diagnostic / Fix |
|---|---|---|
| `Address already in use` | Another instance or port conflict on 8765 / 8766 | Run `ss -lntp '( sport = :8765 or sport = :8766 )'` |
| Client cannot discover deck | Firewall blocking UDP 5353 (mDNS) or UDP 8765 | Ensure `avahi-daemon` or mDNS is allowed in `ufw`/`nftables` |
| Virtual camera device missing | `v4l2loopback` kernel module not loaded | Run `sudo modprobe v4l2loopback video_nr=10` |
| Clipboard sync fails | `wl-paste` or `wl-copy` not installed | Run `sudo pacman -S wl-clipboard` |
| Mic stream has crackles / pops | Wi-Fi packet jitter | Jitter buffer adjusts automatically; ensure 5GHz Wi-Fi |

---

## 9. Verification & Health Check

```bash
# 1. Check service status and memory footprint
systemctl --user status mconnect.service

# 2. Inspect published runtime state
cat /run/user/$(id -u)/mconnect-state.json | jq .

# 3. Verify CLI commands
~/.local/bin/mconnect status --json
~/.local/bin/mconnect devices --json

# 4. Run test suite
cd linux/mconnect && cargo test
```

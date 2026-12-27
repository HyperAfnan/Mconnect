# Linux Daemon (`mconnect`)

| | |
|---|---|
| **Audience** | Contributors, system operators |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep + Arch Linux, 2026-12-28 |
| **Source of truth** | `linux/mconnect/src/`, `linux/mconnect/Cargo.toml`, `packaging/mconnect.service` |

`mconnect` is an asynchronous, single-process Rust/Tokio daemon built for Arch Linux. It handles device discovery, TLS
WebSocket communication, interactive pairing approval, PipeWire audio routing, virtual webcam ingest, wireless ADB and
`scrcpy` screen sharing, clipboard synchronization, and desktop notifications as an unprivileged systemd user service.

---

## 1. Crate Layout

```
linux/mconnect/
├── Cargo.toml            Rust 2024 edition, ThinLTO, codegen-units=4, stripped (v1.0.0)
└── src/
    ├── main.rs           CLI entry point, task supervision, graceful signal shutdown
    ├── config.rs         TOML configuration load/create (~/.config/deck/config.toml)
    ├── identity.rs       Persistent daemon UUID and hostname (identity.json, 0600)
    ├── tls.rs            Self-signed ECDSA P-256 cert/key (cert.pem/key.pem, 0600), mTLS client-cert verifier & SHA-256 fingerprints
    ├── pairing.rs        Pairing session token generation, ASCII/PNG QR render, trusted devices (0600)
    ├── discovery.rs      mDNS service advertisement (_deck._tcp.local.) & UDP broadcast discovery beacon
    ├── server/           TLS/WebSocket listener (:8765), control-socket IPC, auth, sessions & tests
    │   ├── mod.rs        Listener, TLS/WS handshake bounds, pre-auth connection cap
    │   ├── auth.rs       mTLS client-cert verification, hello/pairing approval, capabilities
    │   ├── control.rs    Control-socket IPC (pair_*, devices_*, get_state, audio_bridge_*)
    │   ├── session.rs    Per-connection command dispatch, binary frames & state watches
    │   └── tests.rs      Live mTLS/control/protocol integration tests
    ├── app_state.rs      Explicit AppState (RuntimeState, channels, trust, pairing, rate limiter, TLS)
    ├── channels.rs       watch/broadcast channel split for continuous vs discrete state
    ├── protocol.rs       Strongly-typed wire protocol v2 messages and payload serializers
    ├── runtime_state.rs  Atomic state publisher ($XDG_RUNTIME_DIR/mconnect-state.json, 0600)
    └── actions/
        ├── mod.rs             Allowlist dispatcher & command execution routing
        ├── apps.rs            Session lock (loginctl / Wayland lockers)
        ├── audio.rs           PipeWire / ALSA volume & mute (wpctl, amixer fallback)
        ├── audio_bridge.rs    Bidirectional Opus audio bridge (PC <-> phone)
        ├── audio_router.rs    Event-driven PipeWire output auto-routing worker
        ├── camera.rs          TLS TCP video ingest (:8766) -> FFmpeg H.264 -> V4L2 (/dev/video10)
        ├── clipboard.rs       Wayland wl-paste supervisor & Unix domain socket listener
        ├── clipboard_image.rs Chunked clipboard image sync (0x04 frames, SHA-256, JPEG compression)
        ├── context.rs         Android-package to desktop-window context matching rules
        ├── discord.rs         Discord VC detection, 48kHz Opus mic feeder, call recorder
        ├── jitter_buffer.rs   Single-mutex adaptive PCM jitter buffer
        ├── metrics.rs         RAM telemetry broadcaster (/proc/meminfo, 3 s)
        ├── notifications.rs   Desktop notification mirror & D-Bus pairing approval/actions
        ├── obs.rs             OBS Studio WebSocket v5 client
        ├── pipewire_monitor.rs Native pipewire-rs graph monitor (sinks, routes, Discord streams)
        ├── processes.rs       Guarded /proc process scan and signal dispatcher
        ├── screen_share.rs    Wireless scrcpy session manager (start/stop/off/status)
        └── wireless_adb.rs    Wireless Debugging discovery (tab-aware mDNS), pairing, and connect
```

---

## 2. Daemon Startup Sequence

Executed in `main.rs`:

```mermaid
sequenceDiagram
    participant OS as systemd / Shell
    participant Main as main.rs
    participant State as runtime_state.rs
    participant Net as TLS/WS, Control & Video Sockets
    participant Workers as Background Workers

    OS->>Main: Execute mconnect
    Main->>Main: Load config.toml, identity.json (0600), cert.pem/key.pem (0600)
    Main->>State: Initialize $XDG_RUNTIME_DIR/mconnect-state.json (0600)
    Main->>Net: Bind TLS/WebSocket listener (0.0.0.0:8765) & control socket (0600)
    Main->>Workers: Spawn PipeWire monitor (event-driven audio router + bridge) & Metrics (3s)
    Main->>Workers: Spawn Notification Router (D-Bus)
    Main->>Workers: Spawn Clipboard Supervisor (mconnect-clipboard.sock, 0600)
    Main->>Net: Start mDNS advertisement (_deck._tcp.local.) & UDP beacon
    Main->>OS: Listen for SIGINT / SIGTERM
    Note over Main: Server Accept Loop Active
```

On `SIGINT` or `SIGTERM`:
1. Background tasks (`metrics`, `audio_router`, `clipboard`, `udp_beacon`) are aborted.
2. The mDNS service registration is withdrawn.
3. `runtime_state::cleanup_runtime_state()` marks `running: false` and flushes `$XDG_RUNTIME_DIR/mconnect-state.json`.
4. Process exits with code `0`.

---

## 3. CLI Command Reference

`mconnect` uses `clap` with global flag `-c, --config <FILE>` (which derives the config directory for identity,
trusted devices, pairing state, and TLS certificates from the parent directory of `<FILE>`):

| Command | Subcommands / Flags | Description |
|---|---|---|
| `mconnect` | (none) | Starts the long-running daemon service. |
| `mconnect status` | `[--json]` | Prints daemon UUID, friendly name, bind address, ports, and connected/paired client counts. |
| `mconnect check` | (none) | Validates configuration integrity and identity validity. |
| `mconnect pair` | `[--endpoint HOST:PORT] [--timeout SECS] [--json] [--qr-file PATH] [--approve [ID]] [--deny [ID]] [--list-pending] [--cancel]` | Generates a 60 s pairing session (terminal ASCII QR, JSON, or `0600` PNG), lists/approves/denies pending requests over `mconnect-control.sock`, or cleans up active pairing artifacts (`--cancel`). |
| `mconnect devices` | `[--json] [--revoke DEVICE_ID]` | Lists paired devices in `trusted_devices.toml` or revokes a device by ID (live-reloaded by the daemon). |
| `mconnect adb` | `connect`, `disconnect`, `pair [CODE] [--stdin]`, `status [--json]` | Controls Android Wireless Debugging over the authenticated connection (`--stdin` avoids passing pairing codes in argv). |
| `mconnect screen` | `start [options]`, `stop`, `off`, `status [--json]` | Launches/controls wireless `scrcpy`. `start` supports `--max-size`, `--max-fps`, `--bitrate`, `--no-audio`, `--turn-screen-off`, `--stay-awake`, `--view-only`, `--new-display`, and `--display-spec`. `stop` (also the `screen_share_stop` action) tears down an active share and only then disconnects its wireless ADB transport and disables Wireless Debugging; a `stop` with no active share returns `Screen sharing is not active` and is a no-op (no `adb disconnect`, no `adb_wireless_set_enabled` event, no wireless ADB state change). `off` stops sharing, sends power keyevent, and disables wireless ADB. |
| `mconnect toggle` | `mic`, `record`, `camera` | Toggles phone microphone streaming, desktop VC/mic recording, or virtual camera streaming via `mconnect-control.sock`. |
| `mconnect clip-hook` | (hidden/internal) | Invoked by `wl-paste --watch` to forward clipboard selections to `mconnect-clipboard.sock` (skips sensitive MIME hints). |

---

## 4. Atomic Runtime State Publishing

To support zero-polling desktop shell integration (such as the Dux Modular Shell plugin),
`linux/mconnect/src/runtime_state.rs` publishes daemon state atomically via write-and-rename:

- **Target Path:** `$XDG_RUNTIME_DIR/mconnect-state.json` (mode `0600`; falls back to private
  `/tmp/mconnect-user-<uid>/` with mode `0700` if `XDG_RUNTIME_DIR` is unset).
- **Atomic Semantics:** Writes JSON to `mconnect-state.json.tmp` with mode `0600`, flushes, calls `set_permissions(0600)`,
  renames to `mconnect-state.json`, and enforces `0600` on the target path.
- **Triggers:** Daemon startup/shutdown, client connect/disconnect, camera/mic/headphone/recording state changes,
  pending pairing updates, wireless ADB & screen-share state transitions, clipboard snippets (truncated to 80 chars), and
  paired device count changes.

---

## 5. Storage & File System Layout

| Path | Format | Permissions | Purpose |
|---|---|---|---|
| `~/.config/deck/config.toml` | TOML | `0644` | User daemon configuration. |
| `~/.config/deck/identity.json` | JSON | `0600` | Persistent daemon UUID and hostname. |
| `~/.config/deck/cert.pem` | PEM | `0600` | Self-signed ECDSA P-256 TLS certificate. |
| `~/.config/deck/key.pem` | PEM | `0600` | TLS private key. |
| `~/.config/deck/trusted_devices.toml` | TOML | `0600` | Authorized client device IDs and client-certificate SHA-256 fingerprints (no bearer tokens). |
| `~/.config/deck/active_pairing.json` | JSON | `0600` | Ephemeral pairing token payload (removed on consume, expire, or `--cancel`). |
| `$XDG_RUNTIME_DIR/mconnect-state.json` | JSON | `0600` | Live runtime state for shell widgets and CLI tools. |
| `$XDG_RUNTIME_DIR/mconnect-control.sock` | Socket | `0600` | Local JSON-lines IPC socket for CLI commands (`pair`, `adb`, `screen`, `toggle`). |
| `$XDG_RUNTIME_DIR/mconnect-clipboard.sock` | Socket | `0600` | Unix domain socket for `wl-paste --watch mconnect clip-hook`. |
| `$XDG_STATE_HOME/mconnect/recordings/<session>/` | Opus files | `0700` | Private audio recording segments awaiting SHA-256 verified client sync (UUID-suffixed session IDs; falls back to private runtime dir). |

---

## 6. Background Workers & Cadence

| Worker | Frequency | Resource Impact | Description |
|---|---|---|---|
| **Trusted Devices Watcher** | 500 ms | Minimal (stat mtime) | Reloads `trusted_devices.toml` on change and disconnects revoked clients immediately. |
| **Metrics Broadcaster** | 3 seconds | Low | Reads `/proc/meminfo`, queries OBS WebSocket, and broadcasts telemetry events. |
| **Audio Router** | 5 seconds | Low | Detects Bluetooth, USB, and 3.5mm audio endpoints via PipeWire `pactl` and auto-routes default sink. |
| **Mic Feeder** | 20 ms | Realtime | Pops decoded 48 kHz PCM frames from jitter buffer and pipes them to `pacat` stdin. |
| **Clipboard Supervisor** | Event-driven | Zero idle CPU | Supervises `wl-paste --watch mconnect clip-hook` with `DefaultHasher` `u64` echo suppression. |
| **Notification Listener** | Event-driven | Zero idle CPU | Watches D-Bus `org.freedesktop.Notifications` signals for dismissal/action mirroring and pairing approvals. |

---

## 7. Systemd Service Deployment

`packaging/mconnect.service`:

```ini
[Unit]
Description=MConnect Linux Control Deck Daemon
After=graphical-session.target network.target pipewire.service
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
WantedBy=graphical-session.target
```

Enable and start user service:
```bash
systemctl --user enable --now mconnect.service
```

Enable user lingering if needed:
```bash
loginctl enable-linger $USER
```

---

## 8. Failure Modes

| Symptom | Cause | Diagnostic / Fix |
|---|---|---|
| `Address already in use` | Another instance or port conflict on `8765` / `8766` | Run `ss -lntp '( sport = :8765 or sport = :8766 )'` |
| `mconnect-control.sock not found` | Daemon is not running | Start with `systemctl --user start mconnect.service` |
| Client cannot discover deck | Firewall blocking UDP `5353` (mDNS) or UDP discovery port | Allow mDNS/local subnet traffic in `ufw`/`nftables` |
| Virtual camera device missing | `v4l2loopback` kernel module not loaded | Run `sudo modprobe v4l2loopback video_nr=10 card_label="MConnect Virtual Camera" exclusive_caps=1` |
| Clipboard sync fails | `wl-paste` or `wl-copy` not installed | Run `sudo pacman -S wl-clipboard` |
| Mic stream has crackles / pops | Wi-Fi packet jitter | Ensure 5 GHz Wi-Fi; jitter buffer adapts automatically |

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
~/.local/bin/mconnect adb status --json
~/.local/bin/mconnect screen status --json

# 4. Run test suite
cd linux/mconnect && cargo test --locked
```

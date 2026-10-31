# Linux Daemon (`deckd`)

| | |
|---|---|
| **Audience** | Contributors, operators |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `linux/deckd/src/`, `linux/deckd/Cargo.toml`, `packaging/deckd.service` |

`deckd` is a single-process Tokio daemon that advertises the desktop over mDNS, authenticates the phone, and executes
allowlisted actions. It is unprivileged, runs as a systemd user service, and targets under 20 MB idle RSS.

## Crate layout

```
linux/deckd/
├── Cargo.toml            Rust 2024, release LTO/strip/panic=abort
└── src/
    ├── main.rs           CLI, startup, task supervision, signal handling
    ├── config.rs         TOML config load/create + defaults
    ├── identity.rs       Persistent daemon UUID (0600)
    ├── pairing.rs        QR payload, pairing session, trusted devices
    ├── discovery.rs      mDNS advertisement (`mdns-sd`)
    ├── server.rs         WebSocket listener, auth, dispatch, event fan-out
    ├── protocol.rs       Wire message structs/constructors
    ├── actions/
    │   ├── mod.rs        Allowlist dispatcher
    │   ├── audio.rs      Volume/mute (wpctl, amixer fallback)
    │   ├── apps.rs       Browser/terminal launch, session lock
    │   ├── processes.rs  /proc scan and guarded kill
    │   ├── metrics.rs    RAM telemetry broadcaster
    │   ├── obs.rs        OBS-WebSocket v5 client
    │   ├── discord.rs    VC detection, call recording, phone mic
    │   ├── jitter_buffer.rs  Adaptive PCM buffer
    │   └── audio_router.rs   Bluetooth/USB/wired output routing
    └── tray/
        ├── mod.rs        ksni StatusNotifierItem menu
        └── qr_modal.rs   QR PNG + viewer process
```

## Startup sequence

`main.rs`:

1. Parse CLI (`clap`).
2. Determine `~/.config/deck`, load or create `config.toml`.
3. Load or create `identity.json`.
4. If a subcommand was given (`status`, `check`, `pair`, `devices`), run it and exit.
5. Initialize `tracing` with `RUST_LOG` or `logging.level`.
6. Bind the WebSocket listener (`server.bind_address:server.port`).
7. Spawn the metrics broadcaster (3 s) and audio-router worker (5 s).
8. Start the tray applet if a graphical session is present.
9. Spawn the accept loop.
10. Start mDNS advertisement.
11. Wait for `SIGINT`/`SIGTERM`, abort tasks, shut down the tray and mDNS, exit 0.

## CLI reference

| Command | Description |
|---|---|
| `deckd status [--json]` | Daemon id, hostname, bind address, port, paired device count, paths |
| `deckd check` | Validate config and identity, print paths |
| `deckd pair [--endpoint HOST:PORT] [--timeout SECS]` | Write a pairing session, render a terminal QR, wait for approval or timeout |
| `deckd devices` | List paired devices |
| `deckd devices --revoke DEVICE_ID` | Remove a device from `trusted_devices.toml` |

`deckd pair` is how the QR gets to the phone. The tray applet can also start a pairing session and open a QR window
(`feh`, `zenity`, or `xdg-open`).

## Configuration reference

`~/.config/deck/config.toml`, created with defaults on first run:

```toml
[server]
bind_address = "0.0.0.0"   # string; reachable on every interface
port = 8765                # u16

[logging]
level = "info"             # tracing filter

[device]
friendly_name = "..."      # optional; falls back to hostname

[security]
require_approval = true    # parsed, currently NOT enforced
pairing_timeout_secs = 60  # stored; `deckd pair --timeout` is what actually applies
```

`require_approval` is printed by `deckd status` but no approval step exists in the pairing path today. See
[`limitations.md`](./limitations.md).

## Storage

| Path | Contents | Permissions |
|---|---|---|
| `~/.config/deck/config.toml` | Configuration | Default |
| `~/.config/deck/identity.json` | Daemon UUID, hostname, creation time | `0600` |
| `~/.config/deck/trusted_devices.toml` | Paired device ids, names, plaintext bearer tokens | Default (see security) |
| `~/.config/deck/active_pairing.json` | Short-lived QR payload; deleted after pairing or expiry | Default |
| `/tmp/desx_recordings/<session>/chunk_%04d.opus` | Recording segments awaiting phone acknowledgement | — |

## Background workers

| Worker | Interval | Notes |
|---|---|---|
| Metrics broadcaster | 3 s | Skips all work when no client is subscribed; reads `/proc/meminfo`, queries OBS, reconciles Discord state, forwards cached routing state |
| Audio router | 5 s | Executes `pactl` and can change the system default sink |
| Mic feeder | 20 ms | Pops a frame and writes it to `pacat` stdin |
| Recording dispatcher | 1 s | Detects a completed segment, base64-encodes it, broadcasts it |
| Pairing modal | 400 ms | Polls for approval/expiry/closed window |

The audio router hands the system over every 5 seconds to the preferred device (Bluetooth > USB > 3.5 mm) whenever
the feature is enabled. This overrides a manual sink choice; see [`features/audio-routing.md`](./features/audio-routing.md).

## Tray applet

`ksni` registers a StatusNotifierItem with:

- Connection status and last device name.
- **Pair new device** — writes a pairing session and opens the QR in a viewer window.
- **Paired devices** — per-device revoke (writes the file; the running daemon keeps its in-memory trust list until
  restart).
- **Copy WebSocket URL** — `wl-copy`.
- **Restart/stop service** — shells out to `systemctl --user`.

If neither `WAYLAND_DISPLAY` nor `DISPLAY` is set, the tray is skipped and the daemon still runs.

## systemd unit

`packaging/deckd.service`:

```ini
[Unit]
Description=desx Linux Control Deck Daemon
After=default.target network.target pipewire.service
Wants=pipewire.service
StartLimitIntervalSec=0

[Service]
Type=simple
ExecStart=%h/.local/bin/deckd
Restart=always
RestartSec=2
Environment=RUST_LOG=info
Slice=app.slice

[Install]
WantedBy=default.target
```

`Restart=always` plus `StartLimitIntervalSec=0` means systemd never gives up. Combined with user linger
(`loginctl enable-linger`) the daemon survives logout. See [`operations.md`](./operations.md).

## Resource budget

- Idle RSS target: under 20 MB (observed ~1.4–7 MB depending on the build and tray).
- No continuous metric polling while no client is connected.
- The audio router still polls `pactl` every 5 seconds; that is a known cost, not an event-driven design.

## Failure modes

| Symptom | Cause | Where to look |
|---|---|---|
| `Address already in use` | Another daemon/port conflict | `ss -lntp`, `systemctl --user status deckd` |
| Tray missing | No graphical session / no SNI host | journal; `echo $WAYLAND_DISPLAY` |
| Commands time out | Blocking `pactl`/`ffmpeg` work holds the connection task | `journalctl --user -u deckd -f` |
| OBS card absent | OBS not running, or WebSocket server disabled on 4455 | journal `OBS process detected, but WebSocket unreachable` |
| Stale `desx_mic` | Previous crash left modules/pacat behind | `pactl list short sources`, `pgrep -af pacat` |

## Verification

```bash
cd linux/deckd
cargo build
cargo test classify_frame test_vc_        # safe subset; see docs/testing.md
cargo build --release
~/.local/bin/deckd status
systemctl --user status deckd
```

## Related

- [`architecture.md`](./architecture.md)
- [`protocol.md`](./protocol.md)
- [`audio.md`](./audio.md)
- [`operations.md`](./operations.md)
- [`security.md`](./security.md)

# Architecture

| | |
|---|---|
| **Audience** | Contributors |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `linux/deckd/src/`, `android/app/src/main/java/dev/desx/`, `protocol/v1.md` |

desx is two applications and one wire protocol. This page describes the components, where state lives, and how a
command or an audio frame travels end to end. Subsystem detail lives in [`daemon.md`](./daemon.md),
[`android-app.md`](./android-app.md), [`connectivity.md`](./connectivity.md), and [`audio.md`](./audio.md).

## System context

```mermaid
flowchart LR
    subgraph Phone["Android phone"]
        UI["Compose UI"]
        Session["DeckSession (app-scoped)"]
        FGS["DeckService (foreground)"]
        Mic["PhoneMicStreamer"]
        Stitch["OggOpusStitcher"]
    end

    subgraph Desktop["Arch Linux desktop"]
        Daemon["deckd (Tokio)"]
        PW["PipeWire / PulseAudio"]
        OBS["OBS Studio (WebSocket v5)"]
        Discord["Discord client"]
        Niri["Niri compositor"]
        SD["systemd --user"]
        Disk["~/.config/deck + /tmp/desx_recordings"]
    end

    UI --> Session
    Session --> FGS
    Session --> Mic
    Session <-->|"WebSocket :8765 (plaintext)"| Daemon
    Daemon --> PW
    Daemon --> OBS
    Daemon --> Niri
    Daemon --> Disk
    Daemon -.->|"pactl introspection"| Discord
    Mic -->|"binary frames"| Daemon
    Daemon -->|"recording chunks"| Stitch
    SD --> Daemon
```

desx does not use a cloud service, an account, or a relay. Both sides must be reachable on the same LAN.

## Components

| Component | Responsibility | Entry point |
|---|---|---|
| Android UI | Three screens, dashboard cards, tile grid | `MainActivity.kt`, `ui/DeckScreen.kt` |
| `DeckSession` | Owns pairing, layout, connection, and audio for the whole process | `session/DeckSession.kt` |
| `DeckService` | Foreground anchor, wake lock, notification, mic foreground type | `service/DeckService.kt` |
| `DeckConnectionManager` | WebSocket, handshake, reconnect, command correlation, chunk persistence | `connection/DeckConnectionManager.kt` |
| `PhoneMicStreamer` | `AudioRecord` capture, DSP, gain/limiter, Opus frames | `audio/PhoneMicStreamer.kt` |
| `OggOpusStitcher` | Unifies segmented Opus into one file in MediaStore | `audio/OggOpusStitcher.kt` |
| `DeckDiscoveryService` | Android NSD discovery and multicast lock | `discovery/DeckDiscoveryService.kt` |
| `PairingManager` | Encrypted paired-deck storage, client device id | `pairing/PairingManager.kt` |
| `deckd` | Listener, auth, command dispatch, telemetry, integrations | `linux/deckd/src/main.rs` |
| `actions/*` | Allowlisted desktop operations | `linux/deckd/src/actions/` |
| Dux Shell Plugin | Native status, pair, revoke, stats widget | `dux-plugin/` |

## Deployment topology

**Android**

- Single `MainActivity`; all long-lived state is in `DesxApp.session` so Activity recreation does not drop the
  socket or leave the microphone running.
- `DeckService` is a foreground service with `foregroundServiceType="connectedDevice|microphone"`. It holds a
  partial wake lock for the session and posts an ongoing notification with a Disconnect action.
- State flows are exposed by `DeckConnectionManager` and collected with `collectAsStateWithLifecycle`.

**Desktop**

- One `deckd` process under `systemd --user`, `Restart=always`, `StartLimitIntervalSec=0`, with user linger so it
  starts at boot. See [`operations.md`](./operations.md).
- One Tokio runtime; the WebSocket accept loop spawns a task per connection.
- Desktop UI and status is provided by the native Dux Modular Shell plugin (`dux-plugin`) via `$XDG_RUNTIME_DIR/deckd-state.json`.

## Runtime model

| Task / thread | Cadence | Work |
|---|---|---|
| `server::run` accept loop | event-driven | Accepts TCP, spawns `handle_connection` |
| `handle_connection` | event-driven | Handshake, commands, binary audio, event forwarding |
| `run_metrics_broadcaster` | 3 s | RAM metrics, OBS state, Discord state + reconciliation, cached routing state |
| `run_audio_router_worker` | 5 s | Detect BT/USB/wired output and auto-route |
| Mic feeder | 20 ms | Pop jitter-buffer frame → `pacat` stdin |
| Recording dispatcher | 1 s | Detect completed 10 s segment → base64 → broadcast |
| Tray | event-driven | Menu actions, QR modal |
| Android main thread | — | Compose, permission prompts, service intents |
| OkHttp reader thread | event-driven | WebSocket callbacks, command results, audio send |
| Android IO/Default scopes | event-driven | Chunk persistence, mic start/stop, reconnect |

## Data flows

**Command → result**

```mermaid
sequenceDiagram
    participant UI as Compose
    participant CM as DeckConnectionManager
    participant D as deckd
    participant A as actions::execute_action
    UI->>CM: sendCommand(action, params)
    CM->>CM: pendingCommandCallbacks[id] = callback + 10s timeout
    CM->>D: {"type":"command","id":...,"payload":{action,params}}
    D->>A: dispatch (allowlist match)
    A-->>D: Result<String>
    D-->>CM: {"type":"result","id":...,"payload":{success,action,message}}
    CM->>CM: remove pending, cancel timeout
    CM-->>UI: callback(success, message)
```

**Phone microphone**

```mermaid
sequenceDiagram
    participant UI as UI/Service
    participant CM as DeckConnectionManager
    participant MS as PhoneMicStreamer
    participant D as deckd
    UI->>CM: startPhoneMic()
    CM->>D: discord_mic_start
    D->>D: load desx_mic_sink + remap source, spawn pacat, start feeder
    D-->>CM: result success
    CM->>MS: startStreaming()
    loop every 20 ms
        MS->>CM: Opus/PCM frame (0x01/0x00 prefix)
        CM->>D: binary WebSocket frame
        D->>D: decode → jitter buffer → pacat (20 ms cadence)
    end
```

## State ownership

| State | Owner | Lifetime | Persisted |
|---|---|---|---|
| Paired decks, auth token | `PairingManager` | Process | Encrypted `SharedPreferences` |
| Client device id | `PairingManager` | Process | Encrypted `SharedPreferences` |
| Connection status, host, capabilities | `DeckConnectionManager` | Process | No |
| Discord/OBS/metrics snapshots | `DeckConnectionManager` | Process | No |
| Recording chunks | `DeckConnectionManager` | Until stitch | App cache |
| Mic error message | `DeckConnectionManager` | Until consumed | No |
| Tile layout | `DeckLayoutManager` | Process | `SharedPreferences` (read-only defaults today) |
| Audio preferences | `MainActivity` | Process | `desx_audio_prefs` |
| Active screen | Compose `remember` | Activity | No |
| Daemon identity | `identity.json` | Install | Yes, `0600` |
| Trusted devices | `trusted_devices.toml` | Install | Yes |
| Pairing session | `active_pairing.json` | 60 s | Yes |
| Recording while active | daemon statics | Process | `/tmp` until acked |
| Audio routing state | daemon statics | Process | No |

## Trust boundaries

- The LAN is **not** trusted. Any peer can open a WebSocket to port 8765 and attempt pairing or authentication.
- Authentication is a bearer token over a plaintext channel today; see [`security.md`](./security.md) and
  [`decisions/0006`](./decisions/0006-plaintext-websocket-pending-tls.md).
- The daemon executes only allowlisted actions; there is no shell passthrough.
- The phone can trigger desktop audio capture and microphone routing, so a compromised token has real privacy impact.

## Related

- [`daemon.md`](./daemon.md)
- [`android-app.md`](./android-app.md)
- [`protocol.md`](./protocol.md)
- [`connectivity.md`](./connectivity.md)
- [`audio.md`](./audio.md)

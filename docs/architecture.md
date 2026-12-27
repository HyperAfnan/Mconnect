# Architecture

| | |
|---|---|
| **Audience** | Contributors, system architects |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep, 2026-12-28 |
| **Source of truth** | `linux/mconnect/src/`, `android/app/src/main/java/dev/desx/`, `dux-plugin/`, `protocol/v2.md` |

MConnect is composed of three interconnected applications operating over a shared local-network protocol:
1. **Android Application (`dev.desx`):** Kotlin / Jetpack Compose / Material 3 control deck, telemetry viewer, phone microphone streamer, and virtual webcam.
2. **Arch Linux Daemon (`mconnect`):** Minimal-footprint Rust / Tokio service managing allowlisted system actions, PipeWire audio routing, V4L2 virtual webcam ingest, clipboard synchronization, and atomic runtime state.
3. **Dux Modular Shell Plugin (`dux-plugin`):** Native QML / Quickshell extension providing real-time top bar indicators and Control Center management.

---

## 1. System Context & Topologies

```mermaid
flowchart TD
    subgraph Phone["Android Phone (dev.desx)"]
        UI["Compose M3 v2 UI (Home / Control / Settings)"]
        Session["DeckSession (Application Scope)"]
        FGS["DeckService (Foreground Service)"]
        Mic["PhoneMicStreamer (Opus 48kHz)"]
        Cam["Virtual Camera Streamer"]
        Stitch["OggOpusStitcher"]
    end

    subgraph Desktop["Arch Linux Desktop (mconnect & dux-plugin)"]
        subgraph Daemon["Control Daemon (mconnect)"]
            WS["WebSocket Server (:8765)"]
            VS["Video Stream Server (:8766)"]
            PW["PipeWire / PulseAudio (desx_mic)"]
            V4L2["v4l2loopback (/dev/video10)"]
            Clip["wl-paste Clipboard Supervisor"]
            RS["Runtime State Publisher"]
        end

        subgraph Shell["Dux Modular Shell (dux-plugin)"]
            StateFile["$XDG_RUNTIME_DIR/mconnect-state.json"]
            Service["MConnectService.qml (FileView inotify)"]
            Bar["DankBar Pill Widget"]
            CC["Control Center Tile & Drawer"]
        end

        OBS["OBS Studio (WebSocket v5)"]
        Discord["Discord Client (pactl / VC detection)"]
        DBus["org.freedesktop.Notifications"]
    end

    UI --> Session
    Session --> FGS
    Session <-->|"WebSocket :8765 (JSON RPC)"| WS
    Mic -->|"Binary Opus Frames"| WS
    Cam -->|"TCP Video Stream :8766"| VS

    WS --> PW
    WS --> OBS
    WS --> Discord
    WS --> DBus
    VS --> V4L2
    Clip <--> WS

    RS -->|atomic write-and-rename| StateFile
    StateFile -->|inotify watchChanges| Service
    Service --> Bar
    Service --> CC
    CC -->|mconnect pair --json / dms qr| WS
```

MConnect operates on the local network (LAN / Wi-Fi) with no cloud accounts, external relays, or tracking services.

---

## 2. Subsystem Components

| Component | Responsibility | Source Path |
|---|---|---|
| **Android UI** | Material 3 v2 drawer shell, Home, Control (5×2 tiles, clipboard, inline High RAM tasks), Settings, About | `android/app/src/main/java/dev/desx/ui/` |
| **DeckSession** | App-scoped singleton owning pairing, connection, layout, audio | `android/app/src/main/java/dev/desx/session/DeckSession.kt` |
| **DeckService** | Foreground service anchor holding wake lock and notification | `android/app/src/main/java/dev/desx/service/DeckService.kt` |
| **DeckConnectionManager** | WebSocket lifecycle, command correlation, chunk reassembly | `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt` |
| **PhoneMicStreamer** | Low-latency 48kHz audio capture, hardware DSP, Opus encoding | `android/app/src/main/java/dev/desx/audio/PhoneMicStreamer.kt` |
| **OggOpusStitcher** | Lossless stitcher writing unified audio files to MediaStore | `android/app/src/main/java/dev/desx/audio/OggOpusStitcher.kt` |
| **mconnect Daemon** | Async Rust daemon supervising all system integrations | `linux/mconnect/src/main.rs`, `server.rs` |
| **Runtime State** | Atomic publisher of `$XDG_RUNTIME_DIR/mconnect-state.json` | `linux/mconnect/src/runtime_state.rs` |
| **actions/\*** | Allowlisted desktop actions (audio, apps, metrics, camera, OBS) | `linux/mconnect/src/actions/` |
| **Dux Plugin Widget** | DankBar pill widget with status dot and peripheral badges | `dux-plugin/MConnectWidget.qml` |
| **Control Center View** | Native Control Center tile and expandable detail drawer | `dux-plugin/MConnectWidget.qml` |
| **MConnectService** | QML inotify file watcher and supervised CLI process runner | `dux-plugin/services/MConnectService.qml` |

---

## 3. Runtime Concurrency Model

| Task / Thread | Cadence | Execution / Responsibility |
|---|---|---|
| `server::run` accept loop | Event-driven | Accepts incoming TCP connections and spawns connection tasks |
| `handle_connection` | Event-driven | WebSocket handshake, JSON command dispatch, binary Opus ingest |
| `run_metrics_broadcaster` | 3 seconds | Reads RAM telemetry, OBS status, and Discord VC state |
| `run_audio_router_worker` | 5 seconds | Detects Bluetooth / USB / wired output changes and auto-routes |
| Clipboard supervisor | Event-driven | `wl-paste --watch` child process connected via Unix domain socket |
| Mic feeder | 20 ms | Pulls jitter-buffer PCM frames and feeds `pacat` stdin |
| Notification D-Bus listener | Event-driven | Watches `ActionInvoked` and `NotificationClosed` on session bus |
| Dux Shell `FileView` | Event-driven (inotify) | Reacts to `$XDG_RUNTIME_DIR/mconnect-state.json` atomic rewrites |
| Android OkHttp reader | Event-driven | Reads incoming frames, dispatches results and recording chunks |
| Android AudioRecord worker | 20 ms | Captures PCM audio, encodes with libopus, sends binary frames |

---

## 4. End-to-End Data Flows

### Command Dispatch & Response

```mermaid
sequenceDiagram
    participant UI as Compose M3 UI
    participant CM as DeckConnectionManager
    participant D as mconnect Server
    participant Act as actions::execute_action

    UI->>CM: sendCommand("audio_volume_set", { "sink": "@DEFAULT_SINK@", "volume": 80 })
    CM->>CM: Register pending callback with 10s timeout
    CM->>D: {"type":"command","id":"req-1","payload":{"action":"audio_volume_set",...}}
    D->>Act: Match allowlisted action
    Act-->>D: Result Ok("Volume set to 80%")
    D-->>CM: {"type":"result","id":"req-1","payload":{"success":true,"message":"..."}}
    CM->>CM: Resolve pending callback & cancel timeout
    CM-->>UI: Update UI state
```

### Control Center Inotify Synchronization

```mermaid
sequenceDiagram
    participant Phone as Android Phone
    participant D as mconnect Daemon
    participant State as /run/user/1000/mconnect-state.json
    participant Dux as Dux Modular Shell (MConnectService)
    participant UI as Control Center / DankBar

    Phone->>D: WebSocket Handshake Authenticated
    D->>D: Update in-memory state (client, connected: true)
    D->>State: Write temp file & atomic rename
    State-->>Dux: Kernel inotify event triggered
    Dux->>Dux: Parse updated JSON payload
    Dux-->>UI: Reactive property bindings update
    Note over UI: DankBar pill displays 🟢 realme RMX3868<br/>Control Center tile lights up "Connected"
```

---

## 5. Security & Trust Boundaries

1. **Local Network Exposure:** The daemon binds to the local interface. While discoverable over mDNS, unauthorized clients cannot execute commands without a valid, paired device-bound client certificate: protocol v2 enforces mandatory mutual TLS and matches the client-certificate SHA-256 fingerprint against `trusted_devices.toml` (no static bearer tokens).
2. **Cryptographic Device Pairing:** Ephemeral pairing tokens generated via `mconnect pair` live for 60 seconds, use a single-use token checked in constant time, and require explicit desktop approval before the client certificate fingerprint is trusted.
3. **Strict Action Allowlisting:** There is no arbitrary shell execution over the wire. All actions (`audio_volume_up`, `system_lock`, `obs_set_scene`, etc.) are mapped to hardcoded, validated handler functions in `actions/`.
4. **Echo Suppression:** Desktop and phone clipboards are hashed with SHA-256 before synchronization to eliminate infinite replication loops.

---

## 6. Related Documentation

- [`daemon.md`](./daemon.md) — Rust daemon internals and CLI reference
- [`android-app.md`](./android-app.md) — Mobile client architecture, lifecycle, and M3 design
- [`dux-plugin.md`](./dux-plugin.md) — Dux Modular Shell plugin, DankBar, and Control Center
- [`../protocol/v2.md`](../protocol/v2.md) — Canonical wire protocol specification (v2)
- [`audio.md`](./audio.md) — Low-latency audio and microphone pipeline

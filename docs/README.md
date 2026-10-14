# desx Documentation

Welcome to the **desx** documentation. `desx` turns your mobile phone into an interactive wireless macro deck, telemetry monitor, and audio companion for Arch Linux.

---

## 🗺️ Feature Index & Status Matrix

| Feature | Document | Status | Linux Subsystem | Android Subsystem |
|---|---|---|---|---|
| **Device Discovery & Pairing** | [`device-discovery-and-pairing.md`](./device-discovery-and-pairing.md) | ✅ Working | `mdns-sd`, ephemeral tokens, JWT | `NsdManager`, CameraX, Keystore |
| **System Telemetry & Metrics** | [`system-telemetry-and-metrics.md`](./system-telemetry-and-metrics.md) | ✅ Working | `sysinfo`, `/proc` sampling | Compose radial gauges, Live Flow |
| **RAM Tasks & Process Killer** | [`ram-process-manager.md`](./ram-process-manager.md) | ✅ Working | `/proc` scanner, `nix` signals, safety guard | Bottom sheet, kill chip, instant UI |
| **OBS Studio Control** | [`obs-studio-integration.md`](./obs-studio-integration.md) | ✅ Working | `obws` (OBS-WebSocket v5), scene item toggles | Scene switcher row, Source Eye chips |
| **Discord VC Call Recording** | [`discord-vc-recording.md`](./discord-vc-recording.md) | ✅ Working | PipeWire capture, `ffmpeg` 10s chunks, auto-clean | `OggOpusStitcher`, `Recordings/desx/` |
| **Phone as Wireless Microphone** | [`phone-as-microphone.md`](./phone-as-microphone.md) | ⚠️ In Progress | `pacat`, PipeWire null-sink `desx_mic` | `AudioRecord` (VOICE_COMMUNICATION), DSP |
| **Macro Deck Tiles & Actions** | [`macro-tiles-and-actions.md`](./macro-tiles-and-actions.md) | ✅ Working | D-Bus MPRIS, `pactl`, allowlisted actions | 4x3 haptic tile grid, Compose UI |

---

## 🏛️ System Architecture

```mermaid
flowchart TB
    subgraph Phone [Android Device]
        UI[Jetpack Compose Deck Screen]
        AudioIn[AudioRecord VoIP DSP]
        Stitcher[Ogg Opus Stream Stitcher]
        MediaStorage[MediaStore Recordings/desx/]
        ClientWS[OkHttp WebSocket Client]
    end

    subgraph Desktop [Arch Linux Host]
        Daemon[deckd Rust Daemon]
        DBus[D-Bus / MPRIS / PulseAudio / PipeWire]
        FFmpeg[FFmpeg Opus Segmenter]
        OBS[OBS Studio WebSocket v5]
        Pacat[pacat -> desx_mic virtual sink]
    end

    ClientWS <===>|TLS / WebSocket :8765| Daemon
    Daemon -->|Poll / Introspect| DBus
    Daemon -->|Events & Controls| OBS
    FFmpeg -->|10s Opus Chunks| Daemon
    Daemon -->|discord_recording_chunk| ClientWS
    ClientWS --> Stitcher --> MediaStorage
    AudioIn -->|Raw PCM / Voice Chunks| ClientWS
    ClientWS -->|Binary frames| Daemon
    Daemon --> Pacat
```

---

## 📂 Documentation Directory Contents

- [`device-discovery-and-pairing.md`](./device-discovery-and-pairing.md): Zero-configuration discovery via mDNS and single-use QR pairing protocol.
- [`system-telemetry-and-metrics.md`](./system-telemetry-and-metrics.md): Real-time CPU, RAM, and system load streaming.
- [`ram-process-manager.md`](./ram-process-manager.md): Inspecting top memory-consuming processes and safe termination.
- [`obs-studio-integration.md`](./obs-studio-integration.md): Remote control of scenes, sources, and recording state.
- [`discord-vc-recording.md`](./discord-vc-recording.md): Automated Discord call recording, segmented streaming, desktop cleanup, and on-device Opus stitching.
- [`phone-as-microphone.md`](./phone-as-microphone.md): Feeding phone microphone input into a virtual Linux microphone.
- [`macro-tiles-and-actions.md`](./macro-tiles-and-actions.md): The responsive grid of macro tiles for system actions.
- [`plan.md`](./plan.md): Initial project implementation roadmap.

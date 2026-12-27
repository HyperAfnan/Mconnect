# Features

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep, 2026-12-28 |
| **Source of truth** | `linux/mconnect/src/actions/`, `android/app/src/main/java/dev/desx/`, `dux-plugin/` |

One page per user-facing capability. Each page follows the same structure: overview, user flow, protocol contract, implementation map, failure modes, and verification.

---

## Feature Matrix

| Feature | Status | Desktop Subsystem | Android Subsystem | Shell Plugin | Page |
|---|---|---|---|---|---|
| Virtual Camera | Implemented | `actions/camera.rs` (`/dev/video10`) | `ControlScreen` tile + `SettingsScreen` | `HardwareStatusCard.qml` | [`camera.md`](./camera.md) |
| Clipboard Synchronization | Implemented | `actions/clipboard.rs` (`wl-paste`) | `ControlScreen` card/tile + `SettingsScreen` | `HardwareStatusCard.qml` | [`clipboard.md`](./clipboard.md) |
| Phone Microphone Streaming | Implemented | `actions/discord.rs`, `jitter_buffer.rs` | `ControlScreen` tile + `SettingsScreen` | `HardwareStatusCard.qml` | [`../audio.md`](../audio.md) |
| Discord VC Auto-Recording | Implemented | `actions/discord.rs` | `ControlScreen` Record tile, `OggOpusStitcher` | — | [`discord-recording.md`](./discord-recording.md) |
| Notification Mirror & Reply | Implemented | `actions/notifications.rs` | `SettingsScreen` + `AppNotificationsScreen` | — | [`notifications.md`](./notifications.md) |
| Audio Output Routing & Bridge | Implemented | `actions/audio_router.rs`, `actions/audio_bridge.rs` | `ControlScreen` cycle tile + banner, `SettingsScreen` | `HardwareStatusCard.qml` | [`audio-routing.md`](./audio-routing.md) |
| OBS Studio Remote | Implemented (daemon) | `actions/obs.rs` | Legacy `ObsStudioCard.kt` (not in v2 UI) | — | [`obs-studio.md`](./obs-studio.md) |
| Quick Control Tiles | Implemented | `actions/audio.rs`, `actions/apps.rs` | `ControlScreen` 5×2 tile grid | — | [`macro-tiles.md`](./macro-tiles.md) |
| System Telemetry & RAM | Implemented | `actions/metrics.rs` | `ControlScreen` inline High RAM tasks | `DeviceHeader.qml` | [`telemetry.md`](./telemetry.md) |
| Process Manager & Task Killer | Implemented | `actions/processes.rs` | `ControlScreen` inline card + confirm dialog | — | [`process-manager.md`](./process-manager.md) |
| Discovery & Dynamic QR Pairing | Implemented | `discovery.rs`, `pairing.rs` | `HomeScreen`, `PairingScreen` | `PairingModal.qml` (`dms qr`) | [`../connectivity.md`](../connectivity.md) |
| In-App Updater (Android) | Implemented | — | `Settings → Updates`, `UpdateCheckWorker` | — | [`../android-app.md`](../android-app.md#5b-in-app-updater) |
| Dux Shell & Control Center | Implemented | `runtime_state.rs` (`mconnect-state.json`) | — | `MConnectWidget.qml` | [`../dux-plugin.md`](../dux-plugin.md) |

---

## Related Documentation

- [`../architecture.md`](../architecture.md) — Subsystem connectivity and data paths
- [`../../protocol/v2.md`](../../protocol/v2.md) — Protocol commands, events, and error codes
- [`../daemon.md`](../daemon.md) — Linux daemon internals and runtime state publishing
- [`../android-app.md`](../android-app.md) — Android application architecture and Material 3 design system
- [`../dux-plugin.md`](../dux-plugin.md) — Dux Modular Shell plugin architecture and Control Center integration

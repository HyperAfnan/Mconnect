# Features

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented & Live Verified |
| **Verified against** | `29bb5ce` + working tree, 2026-11-11 |
| **Source of truth** | `linux/mconnect/src/actions/`, `android/app/src/main/java/dev/desx/`, `dux-plugin/` |

One page per user-facing capability. Each page follows the same structure: overview, user flow, protocol contract, implementation map, failure modes, and verification.

---

## Feature Matrix

| Feature | Status | Desktop Subsystem | Android Subsystem | Shell Plugin | Page |
|---|---|---|---|---|---|
| Virtual Camera | Implemented | `actions/camera.rs` (`/dev/video10`) | `CameraControlCard.kt` | `HardwareStatusCard.qml` | [`camera.md`](./camera.md) |
| Clipboard Synchronization | Implemented | `actions/clipboard.rs` (`wl-paste`) | `ClipboardControlCard.kt` | `HardwareStatusCard.qml` | [`clipboard.md`](./clipboard.md) |
| Phone Microphone Streaming | Implemented | `actions/discord.rs`, `jitter_buffer.rs` | `PhoneMicStreamer.kt` | `HardwareStatusCard.qml` | [`../audio.md`](../audio.md) |
| Discord VC Auto-Recording | Implemented | `actions/discord.rs` | `DiscordVcCard.kt`, `OggOpusStitcher` | — | [`discord-recording.md`](./discord-recording.md) |
| Notification Mirror & Reply | Implemented | `actions/notifications.rs` | `NotificationSyncCard.kt` | — | [`notifications.md`](./notifications.md) |
| Audio Output Routing | Implemented | `actions/audio_router.rs` | `BluetoothAudioCard.kt` | — | [`audio-routing.md`](./audio-routing.md) |
| OBS Studio Remote | Implemented | `actions/obs.rs` | `ObsStudioCard.kt` | — | [`obs-studio.md`](./obs-studio.md) |
| Macro Deck Keypad | Implemented | `actions/audio.rs`, `actions/apps.rs` | `MacroDeckTab.kt`, `DeckTileButton.kt` | — | [`macro-tiles.md`](./macro-tiles.md) |
| System Telemetry & RAM | Implemented | `actions/metrics.rs` | `SystemMetricsSheet.kt` | `DeviceHeader.qml` | [`telemetry.md`](./telemetry.md) |
| Process Manager & Task Killer | Implemented | `actions/processes.rs` | `SystemMetricsSheet.kt` | — | [`process-manager.md`](./process-manager.md) |
| Discovery & Dynamic QR Pairing | Implemented | `discovery.rs`, `pairing.rs` | `DeckDiscoveryService`, `PairingScreen` | `PairingModal.qml` (`dms qr`) | [`../connectivity.md`](../connectivity.md) |
| Dux Shell & Control Center | Implemented | `runtime_state.rs` (`mconnect-state.json`) | — | `MConnectWidget.qml` | [`../dux-plugin.md`](../dux-plugin.md) |

---

## Related Documentation

- [`../architecture.md`](../architecture.md) — Subsystem connectivity and data paths
- [`../../protocol/v1.md`](../../protocol/v1.md) — Protocol commands, events, and error codes
- [`../daemon.md`](../daemon.md) — Linux daemon internals and runtime state publishing
- [`../android-app.md`](../android-app.md) — Android application architecture and Material 3 design system
- [`../dux-plugin.md`](../dux-plugin.md) — Dux Modular Shell plugin architecture and Control Center integration

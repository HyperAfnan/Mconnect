# Features

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `linux/deckd/src/actions/`, `android/app/src/main/java/dev/desx/` |

One page per user-facing capability. Each page follows the same structure: overview, user flow, protocol contract,
implementation map, failure modes, verification.

## Matrix

| Feature | Status | Desktop subsystem | Android subsystem | Page |
|---|---|---|---|---|
| Macro tiles / allowlisted actions | Implemented | `actions/audio.rs`, `actions/apps.rs` | `DeckScreen` tile grid, `DeckTile` | [`macro-tiles.md`](./macro-tiles.md) |
| System telemetry | Implemented | `actions/metrics.rs` | RAM badge, metrics sheet | [`telemetry.md`](./telemetry.md) |
| Process manager | Implemented | `actions/processes.rs` | `SystemMetricsSheet` | [`process-manager.md`](./process-manager.md) |
| OBS Studio control | Implemented | `actions/obs.rs` | `ObsStudioCard` | [`obs-studio.md`](./obs-studio.md) |
| Discord call recording | Implemented | `actions/discord.rs` | `OggOpusStitcher`, chunk sync | [`discord-recording.md`](./discord-recording.md) |
| Phone microphone | Implemented | `actions/discord.rs`, `jitter_buffer.rs` | `PhoneMicStreamer`, `OpusEncoderWrapper` | [`../audio.md`](../audio.md) |
| Audio output routing | Implemented | `actions/audio_router.rs` | `BluetoothAudioCard` | [`audio-routing.md`](./audio-routing.md) |
| Discovery and pairing | Partial | `discovery.rs`, `pairing.rs`, `server.rs` | `DeckDiscoveryService`, `PairingScreen` | [`../connectivity.md`](../connectivity.md) |
| Persistent background session | Implemented | — | `DeckSession`, `DeckService` | [`../android-app.md`](../android-app.md) |

**Partial** for discovery/pairing: it works, but the desktop approval step described in the original plan is not
enforced. See [`../limitations.md`](../limitations.md).

## Related

- [`../architecture.md`](../architecture.md) — how the subsystems connect
- [`../protocol.md`](../protocol.md) — the commands and events behind these features

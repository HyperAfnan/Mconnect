# Protocol

| | |
|---|---|
| **Audience** | Integrators, contributors |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `protocol/v1.md` (normative), `linux/deckd/src/protocol.rs`, `actions/mod.rs`, `android/.../model/Protocol.kt` |

`protocol/v1.md` defines the wire format. This page is the catalogue: the complete list of message types, actions,
events, and error paths as implemented. If this page and `protocol/v1.md` disagree, the protocol document is correct
and this page needs fixing.

## Envelope

All text frames are UTF-8 JSON:

```json
{ "type": "command", "id": "cmd-uuid", "payload": { } }
```

`id` is optional for server-initiated events, required for request/response correlation on commands and pairing.

Transport: WebSocket, default port `8765`. **The current implementation is plaintext `ws://`.** See
[`security.md`](./security.md).

## Authentication

| Step | Direction | Notes |
|---|---|---|
| `pair_request` | client → daemon | `{pairing_token, device_id, device_name}`; token comes from the QR |
| `pair_response` | daemon → client | `{status:"approved", permanent_token}` |
| `hello` | client → daemon | `{protocol_version, device_id, client_name, auth_token}` |
| `welcome` | daemon → client | `{protocol_version, daemon_id, hostname, capabilities}` |
| `auth_error` | daemon → client | `{code, message}`; connection closes |

- Protocol version is an integer and must match exactly (`CURRENT_PROTOCOL_VERSION = 1`).
- Unknown or revoked tokens receive `UNAUTHORIZED`; version drift receives `VERSION_MISMATCH`.
- Pairing tokens are single-use and expire after 60 seconds by default.
- `capabilities` is currently the fixed list `audio_volume, audio_mute, app_launch, system_metrics`. It does not yet
  advertise OBS, Discord, phone mic, or routing, and the client does not gate features on it.

## Command catalogue

Every action below is implemented in `linux/deckd/src/actions/mod.rs` and has no arbitrary-shell escape hatch.

| Action | Params | Effect | Implementation |
|---|---|---|---|
| `audio_volume_up` | — | Default sink +5% via `wpctl`, `amixer` fallback | `actions/audio.rs` |
| `audio_volume_down` | — | Default sink −5% | `actions/audio.rs` |
| `audio_mute_toggle` | — | Toggle default sink mute | `actions/audio.rs` |
| `app_launch_browser` | — | `$BROWSER`, else `xdg-open https://google.com`, else allowlist | `actions/apps.rs` |
| `app_launch_terminal` | — | `$TERMINAL`, else an allowlist of emulators | `actions/apps.rs` |
| `system_lock` | — | `loginctl lock-session`, else a Wayland locker | `actions/apps.rs` |
| `process_kill` | `{pid, force?}` | `kill -15` (or `-9`), refuses PID ≤ 2, self, critical components | `actions/processes.rs` |
| `obs_set_scene` | `{scene}` | `SetCurrentProgramScene` | `actions/obs.rs` |
| `obs_toggle_record` | — | `ToggleRecord` | `actions/obs.rs` |
| `obs_toggle_virtual_cam` | — | `ToggleVirtualCam` | `actions/obs.rs` |
| `obs_toggle_source` | `{scene, item_id, enabled}` | `SetSceneItemEnabled` | `actions/obs.rs` |
| `obs_toggle_window` | — | Focus/background the OBS window through Niri | `actions/obs.rs` |
| `discord_record_toggle` | — | Start/stop segmented VC recording | `actions/discord.rs` |
| `discord_record_start` | — | Explicit start | `actions/discord.rs` |
| `discord_record_stop` | — | Finalize and sync remaining segments | `actions/discord.rs` |
| `discord_mic_toggle` | — | Start/stop the `desx_mic` virtual source | `actions/discord.rs` |
| `discord_mic_start` | — | Explicit start | `actions/discord.rs` |
| `discord_mic_stop` | — | Explicit stop | `actions/discord.rs` |
| `discord_chunk_ack` | `{session_id, chunk_index}` | Delete the desktop copy of a synced segment | `actions/discord.rs` |
| `audio_auto_route_toggle` | `{enabled?}` | Toggle/report auto routing | `actions/audio_router.rs` |
| `audio_route_device_now` | — | Force the preferred output device now | `actions/audio_router.rs` |
| `audio_route_bluetooth_now` | — | Alias of `audio_route_device_now` | `actions/mod.rs` |
| `audio_auto_route_get_state` | — | Recompute routing state | `actions/audio_router.rs` |

Unknown actions return `success:false` with `Action '<name>' is not recognized or not allowlisted`.

## Response

```json
{
  "type": "result",
  "id": "cmd-uuid",
  "payload": { "success": true, "action": "audio_volume_up", "message": "Volume +5%" }
}
```

The client keeps a pending callback per `id` with a **10-second timeout**. If no result arrives, the callback fires
with `success:false, message:"Command timed out after 10s"`. On disconnect, all pending callbacks fail immediately.

## Event catalogue

Events are server-initiated and carry `event_type` plus `data`.

| Event | Cadence | Payload | Producer |
|---|---|---|---|
| `system_metrics` | 3 s | `ram_total_mb, ram_used_mb, ram_percent, high_memory_warning, tasks[]` | `actions/metrics.rs` |
| `obs_state` | 3 s | `is_running, current_scene, scenes[], sources[], is_recording, is_virtual_cam` | `actions/obs.rs` |
| `discord_vc_state` | 3 s | `in_vc, channel_title, is_recording, is_mic_active` | `actions/discord.rs` |
| `audio_routing_state` | 5 s + on change | `enabled, is_connected, device_name, sink_name, device_type, is_active_output, check_interval_secs` | `actions/audio_router.rs` |
| `discord_recording_chunk` | per 10 s segment + final | `session_id, chunk_index, is_last, data_b64` | `actions/discord.rs` |

The metrics loop only produces events while at least one client is subscribed (`broadcast::Sender::receiver_count`).
The broadcast channel holds 64 messages; a slow consumer can miss recording chunks.

## Binary audio frames

Binary WebSocket frames carry phone microphone audio with a one-byte prefix:

| Prefix | Payload | Handling |
|---|---|---|
| `0x01` | Opus packet (~80–120 bytes @ 48 kbps) | Decoded with `opus`; undecodable packets become one 20 ms silence frame, never PCM |
| `0x00` | 1,920 bytes s16le mono | Pushed directly to the jitter buffer |
| anything else | Legacy un-prefixed s16le | Accepted as PCM for compatibility; a legacy frame whose first byte is `0x01` is not supported |

Frames are ignored unless `discord_mic_start` has run (`IS_MIC_ACTIVE`). Full pipeline:
[`audio.md`](./audio.md).

## Error codes

| Code | When |
|---|---|
| `INVALID_PAYLOAD` | Missing/unparseable payload for `hello` or `pair_request` |
| `UNAUTHORIZED` | Device not paired, token mismatch, or command before authentication |
| `VERSION_MISMATCH` | `protocol_version` differs from the daemon |
| `TOKEN_EXPIRED` | Pairing token invalid, already used, or past `expires_at` |

## Versioning

- `protocol_version` is an integer; equality is required today (no forward compatibility shim).
- Adding an action or event is backwards-compatible for old clients (they ignore unknown types).
- Changing payload keys is breaking; update `protocol/v1.md`, `docs/protocol.md`, the Rust structs in `protocol.rs`,
  and the Kotlin `@Serializable` models together.

## Related

- [`protocol/v1.md`](../protocol/v1.md)
- [`connectivity.md`](./connectivity.md)
- [`audio.md`](./audio.md)
- [`features/discord-recording.md`](./features/discord-recording.md)

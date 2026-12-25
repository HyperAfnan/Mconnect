# OBS Studio Control

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `linux/mconnect/src/actions/obs.rs`, `android/.../ui/DeckScreen.kt` (`ObsStudioCard`) |

Remote control of OBS Studio over its WebSocket v5 API: scenes, source visibility, recording, virtual camera, and
window focus through the Niri compositor.

## Connection

- Endpoint: `ws://127.0.0.1:4455` (hard-coded; OBS WebSocket server must be enabled).
- Handshake: waits for `Hello` (op 0), sends `Identify` (op 1, `rpcVersion: 1`), waits for `Identified` (op 2).
- Requests use op 6 (`requestType`, `requestId`, optional `requestData`) and op 7 responses.
- OBS process detection scans `/proc/*/comm` for `obs`; the WebSocket is only attempted when the process exists.
- **No OBS authentication password is supported.** If OBS requires auth, Identify is rejected.
- The metrics loop opens a **new** OBS WebSocket connection every 3 seconds and issues four requests:
  `GetSceneList`, `GetSceneItemList`, `GetRecordStatus`, `GetVirtualCamStatus`.

## Actions

| Action | OBS request | Phone control |
|---|---|---|
| `obs_set_scene` | `SetCurrentProgramScene` | Scene chips |
| `obs_toggle_record` | `ToggleRecord` | Record / Stop Rec |
| `obs_toggle_virtual_cam` | `ToggleVirtualCam` | Virtual Cam / Stop Cam |
| `obs_toggle_source` | `SetSceneItemEnabled` | Source eye chips |
| `obs_toggle_window` | Niri `msg` commands | Open-in-new icon |

Window focus is Niri-specific: `niri msg focused-window`, `niri msg windows`, `niri msg action focus-window --id`.
If OBS is not found it launches `obs`. This will not work on other compositors.

## State event

`obs_state` every 3 seconds:

```json
{
  "is_running": true,
  "current_scene": "Scene 2",
  "scenes": ["Scene", "Scene 2", "BRB"],
  "sources": [{ "id": 1, "name": "Screen Capture", "enabled": true }],
  "is_recording": false,
  "is_virtual_cam": false
}
```

`is_running` is true when the process exists even if the WebSocket is unreachable; in that case the lists are empty.

## UI

`ObsStudioCard` renders only when `is_running`. It shows:
- Recording/virtual-cam badges and toggles.
- A horizontal scene row with optimistic selection (`pendingObsScene`).
- A horizontal source row for the current scene with visibility toggles.

Action failures are currently swallowed by the card (`{ _, _ -> }`) and are not surfaced to the user.

## Failure modes

| Symptom | Cause | Check |
|---|---|---|
| Card missing | OBS not running | `pgrep -x obs` |
| Card present, no scenes | WebSocket disabled or wrong port | OBS → Tools → WebSocket Server Settings |
| Identify rejected | OBS password enabled | Disable auth or implement auth (not supported) |
| Scene switch reverts | OBS rejected the request | journal `OBS` warnings |
| Focus button does nothing | Not running Niri | `niri msg version` |
| Telemetry stutters | New OBS connection every 3 s | journal timing, OBS logs |

## Verification

```bash
# Is OBS listening?
ss -lntp | grep 4455

# Watch daemon ↔ OBS traffic
journalctl --user -u mconnect -f | grep -i obs
```

## Related

- [`../daemon.md`](../daemon.md)
- [`../../protocol/v1.md`](../../protocol/v1.md)
- [`../limitations.md`](../limitations.md)

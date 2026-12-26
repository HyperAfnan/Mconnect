# OBS Studio Control

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | Batch 10 (`#35`, `#47`, `#89`), 2026-12-26 |
| **Source of truth** | `linux/mconnect/src/actions/obs.rs`, `linux/mconnect/src/config.rs`, `android/app/src/main/java/dev/desx/ui/cards/ObsStudioCard.kt` |

Remote control of OBS Studio over its WebSocket v5 API: scenes, source visibility, recording, virtual camera, and
window focus through the Niri compositor.

## Connection & Configuration

Configure under `[obs]` in `~/.config/deck/config.toml`:

```toml
[obs]
enabled = true
websocket_url = "ws://127.0.0.1:4455"
# Optional; omit if OBS WebSocket authentication is disabled.
# Alias `obs_websocket_password` is also accepted.
# Set `chmod 600 ~/.config/deck/config.toml` when storing a password.
websocket_password = "your-obs-password"
```

- **Persistent client:** A single supervised Tokio task maintains the OBS WebSocket v5 connection with exponential backoff (`2s → 4s → 8s → 16s → 30s`).
- **Strict timeouts:** `2s` connect/handshake timeout and `2s` per-request timeout prevent hung OBS sockets from blocking telemetry or commands.
- **Authentication:** Supports OBS WebSocket v5 SHA-256 challenge-response (`Hello` op 0 → `Identify` op 1 → `Identified` op 2). Passwords are redacted from debug output, and `Config::save_to()` writes mode `0600` on Unix when a password is configured.
- **Event subscriptions:** Subscribes to `Scenes | Outputs | SceneItems` (`196`), updating a `watch::Sender<ObsState>` immediately on `CurrentProgramSceneChanged`, `SceneListChanged`, `RecordStateChanged`, `VirtualcamStateChanged`, `SceneItemEnableStateChanged`, and scene item list changes.
- **Zero-I/O telemetry:** `metrics.rs` reads the cached `watch::Receiver<ObsState>` snapshot synchronously instead of polling OBS every 3 seconds.
- **Process detection:** WebSocket reachability is the primary liveness signal (works for native, Flatpak, AppImage, and wrapped launches). When WS is unreachable, a background `/proc` fallback matches `obs`, `obs64`, `obs-studio`, Flatpak `com.obsproject.Studio`, and OBS AppImages.

## Actions

| Action | OBS request | Phone control |
|---|---|---|
| `obs_set_scene` | `SetCurrentProgramScene` | Scene chips |
| `obs_toggle_record` | `ToggleRecord` | Record / Stop Rec |
| `obs_toggle_virtual_cam` | `ToggleVirtualCam` | Virtual Cam / Stop Cam |
| `obs_toggle_source` | `SetSceneItemEnabled` | Source eye chips |
| `obs_toggle_window` | Niri `msg` commands | Open-in-new icon |

Window focus uses async `tokio::process::Command("niri")` calls with `2s` timeouts and returns a clear error on non-Niri compositors (when `NIRI_SOCKET` is unset or `niri` is missing). If OBS is not open in Niri, it launches `obs` detached (falling back to `flatpak run com.obsproject.Studio` if `obs` is not in `PATH`).

## State event

`obs_state` is broadcast immediately on OBS state changes and included in the 3-second metrics snapshot:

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

`is_running` is `true` whenever OBS WebSocket is connected, or when the fallback `/proc` matcher detects a running OBS process while WS is unreachable (in that case lists are empty).

## UI

> **Note:** The Android v2 UI omits `ObsStudioCard`. The daemon OBS WebSocket client and allowlisted `obs_*` commands
> remain active, and the legacy v1 `ObsStudioCard.kt` file is kept intact in the repository.

Legacy `ObsStudioCard` rendered when `is_running`:
- Recording/virtual-cam badges and toggles.
- A horizontal scene row with optimistic selection (`pendingObsScene`).
- A horizontal source row for the current scene with visibility toggles.

Action failures are currently swallowed by the card (`{ _, _ -> }`) and are not surfaced to the user.

## Failure modes

| Symptom | Cause | Check |
|---|---|---|
| Card missing | OBS not running or `[obs].enabled = false` | `pgrep -af obs` and `config.toml` |
| Card present, no scenes | WebSocket disabled or wrong URL | OBS → Tools → WebSocket Server Settings |
| Identify rejected (code `4009`) | Missing or wrong `[obs].websocket_password` | Verify password & `journalctl --user -u mconnect` |
| Scene switch reverts | OBS rejected the request | journal `OBS` warnings |
| Focus button returns error | Not running Niri (`NIRI_SOCKET` unset) | `niri msg version` |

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

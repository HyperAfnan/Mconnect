# Macro Tiles and Actions

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `android/app/src/main/java/dev/desx/ui/ControlScreen.kt`, `android/app/src/main/java/dev/desx/model/DeckTile.kt`, `linux/mconnect/src/actions/mod.rs` |

In the v2 Android UI, `ControlScreen` exposes a **5×2 quick control tile grid** combining peripheral toggles and
allowlisted desktop actions:

| Tile | Type | Action / Effect |
|---|---|---|
| Mic | Toggle | `DeckService.setMic` (phone mic stream) |
| Camera | Toggle | `camera_start` / `camera_stop` |
| Screen | Toggle | `screen_share_start` / `screen_share_stop` |
| Record | Toggle | `discord_toggle_record` |
| Clipboard | Action | Push current phone clipboard (`clipboard_set`) |
| Audio off / PC → phone / Phone → PC | Cycle | `audio_bridge_start` / `audio_bridge_stop` |
| Wireless debug | Toggle | Wireless ADB connect / disconnect |
| Vol up | Action | `audio_volume_up` (default sink +5%) |
| Vol down | Action | `audio_volume_down` (default sink −5%) |
| Mute | Action | `audio_mute_toggle` (momentary until daemon syncs mute state) |

**Screen tile stop semantics:** `screen_share_stop` only tears down an active share. When a
share is active it stops `scrcpy` and then disables wireless ADB for that session; when nothing
is being shared (e.g. a stale tile tap after the `scrcpy` window was closed manually) the daemon
replies `Screen sharing is not active` without running `adb disconnect`, broadcasting
`adb_wireless_set_enabled { enabled: false }`, or changing wireless ADB state. Use the explicit
Wireless debug tile (`adb_wireless_disconnect`) to disconnect ADB when no share is active.

> Legacy v1 launcher/lock tiles (`app_launch_browser`, `app_launch_terminal`, `system_lock`) remain supported by the
> Linux daemon allowlist and in the unused `DeckLayoutManager` / `MacroDeckTab.kt` files, but are not shown in the v2 UI.

## Legacy default tiles (`DeckLayoutManager`)

| Tile | Action | Desktop effect |
|---|---|---|
| Vol + | `audio_volume_up` | Default sink +5% (`wpctl`, `amixer` fallback) |
| Vol − | `audio_volume_down` | Default sink −5% |
| Mute | `audio_mute_toggle` | Toggle default sink mute |
| Browser | `app_launch_browser` | `$BROWSER` / `xdg-open` / allowlist |
| Terminal | `app_launch_terminal` | `$TERMINAL` / allowlist |
| Lock | `system_lock` | `loginctl lock-session` / Wayland locker |

The grid is `LazyVerticalGrid(columns = Fixed(2))`. Tiles render icon, title, and the action name; a tap animates,
fires haptic feedback, and briefly shows the daemon's result message.

## Dispatch flow

```mermaid
sequenceDiagram
    participant T as Tile
    participant CM as DeckConnectionManager
    participant D as mconnect
    T->>CM: sendCommand(action)
    CM->>D: command {id, action}
    D->>D: allowlist dispatch
    D-->>CM: result {success, message}
    CM-->>T: callback
    T->>T: border green/red for 1.2 s + message
```

- Every command gets a client-generated id and a 10-second timeout.
- A duplicate or unknown action is rejected by the daemon, not executed.
- There is no arbitrary shell execution path; see [`../../protocol/v1.md`](../../protocol/v1.md) for the full catalogue.

## State and persistence

- `DeckTile` is a `@Serializable` model (`id`, `title`, `action`, `iconName`, `colorHex`, `position`).
- `DeckLayoutManager` can read a saved list and falls back to the six defaults. There is currently no UI to edit,
  reorder, add, or persist tiles; `getTiles()` is the only call site.
- Tile execution status is local Compose state and resets after 1.2 seconds.

## Failure modes

| Symptom | Cause | Check |
|---|---|---|
| Tile does nothing | Not connected | Status banner / Toast "Not connected to daemon" |
| Tile turns red | Daemon rejected the action | Message under the title; journal `Unknown or disallowed action` |
| Volume command succeeds but nothing changes | Wrong default sink / muted device | `pactl info`, `wpctl status` |
| Browser/terminal fails | No browser/terminal found | journal `No compatible … found` |
| Lock fails | No logind session and no Wayland locker | journal `Could not lock desktop session` |

## Related

- [`../../protocol/v1.md`](../../protocol/v1.md)
- [`../daemon.md`](../daemon.md)
- [`../troubleshooting.md`](../troubleshooting.md)

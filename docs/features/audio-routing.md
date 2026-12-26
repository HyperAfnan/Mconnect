# Audio Output Routing

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | `8d0bfe8`, 2026-12-26 |
| **Source of truth** | `linux/mconnect/src/actions/{audio_router,metrics}.rs`, `android/app/src/main/java/dev/desx/ui/cards/BluetoothAudioCard.kt` |

Keeps desktop audio on the best connected output: Bluetooth first, then USB, then 3.5 mm wired headphones (detected
through ALSA jack sense). The router runs every 5 seconds on the daemon (and `metrics.rs` also re-broadcasts the cached
routing state every 3 seconds while a subscriber exists) and surfaces a status card on the phone.

## Detection

`pactl list sinks` is parsed for:

| Type | Signal |
|---|---|
| Bluetooth | `device.bus = "bluetooth"`, `device.api = "bluez5"`, `api.bluez5.connection = "connected"`, or a `bluez_output.*` name |
| USB | `device.bus = "usb"` or an `alsa_output.usb-*` name |
| Wired | A line inside the `Ports:` section containing `headphone` with `available` and not `not available` |

Priority: **Bluetooth > USB > wired**. The first match wins.

## Routing & Broadcast Cadence

Every 5 seconds (`DEFAULT_ROUTING_CHECK_INTERVAL_SECS` in `audio_router.rs`), **only when an authenticated client is subscribed** (`event_tx.receiver_count() > 0`):

1. Read all target devices and the current default sink.
2. If a target exists and auto-routing is enabled and it is not the default, `pactl set-default-sink`.
3. If the target has a port (wired headphones), `pactl set-sink-port` when it is not already active — marking `is_active_output = true` only when both sink and port switches succeed.
4. Broadcast `audio_routing_state`.

Toggling **Auto Audio Routing** persists `[audio_router].enabled` atomically to `config.toml` (loaded on daemon startup). Explicit commands (`audio_auto_route_toggle`, `audio_route_device_now`, `audio_auto_route_get_state`) still run on demand regardless of subscriber count.

In addition, `metrics.rs` reads `audio_router::get_cached_status()` and broadcasts `audio_routing_state` on its
3-second tick whenever `event_tx.receiver_count() > 0`. Because the router check runs continuously, it will switch the
default sink back within 5 seconds if the user manually chooses speakers. Disable **Auto Audio Routing** to keep
manual control.

## State payload

```json
{
  "enabled": true,
  "is_connected": true,
  "device_name": "Wired Headphones (3.5mm Jack)",
  "sink_name": "alsa_output.pci-0000_00_1f.3.analog-stereo",
  "device_type": "wired",
  "is_active_output": true,
  "check_interval_secs": 5
}
```

When nothing is connected, `is_connected` is false and `device_name` keeps the last seen device for context.

## UI

`BluetoothAudioCard` (rendered even when no device is connected):
- Header adapts to `device_type` (`Bluetooth Audio`, `USB Audio`, `Wired Headphones`, `Auto Audio Routing`).
- Status pill: **Active Output**, **Connected**, or **Disconnected**.
- **Route Now** appears when connected but not active.
- **Auto Audio Routing** toggle.

## Actions

| Action | Effect |
|---|---|
| `audio_auto_route_toggle` (`{enabled?}`) | Toggle or set auto-routing; returns the recomputed state |
| `audio_route_device_now` / `audio_route_bluetooth_now` | Force the preferred device now |
| `audio_auto_route_get_state` | Recompute and return state |

## Failure modes

| Symptom | Cause | Check |
|---|---|---|
| Card says connected but audio stays on speakers | Switch failed | journal `Failed to auto-route`; `pactl get-default-sink` |
| Wired headphones not detected | Jack sense not exposed by the card | `pactl list sinks` → `Ports:` |
| Keeps stealing output from speakers | Auto-routing enabled by design | Toggle it off on the card |
| Wrong device chosen | Priority is fixed BT > USB > wired | Disable auto-routing and choose manually |
| State flaps | Two broadcasts (router 5 s + cached metrics 3 s) | Compare timestamps in the journal |

## Verification

```bash
# What the daemon sees
pactl list sinks | grep -E "Name:|Description:|Active Port:|headphone"

# Force a route and watch it
journalctl --user -u mconnect -f | grep -i routing
```

## Related

- [`../daemon.md`](../daemon.md)
- [`../../protocol/v1.md`](../../protocol/v1.md)
- [`../limitations.md`](../limitations.md)

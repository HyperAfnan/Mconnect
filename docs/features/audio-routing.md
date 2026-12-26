# Audio Output Routing

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | `8d0bfe8`, 2026-12-26 |
| **Source of truth** | `linux/mconnect/src/actions/{audio_router,metrics}.rs`, `android/app/src/main/java/dev/desx/ui/ControlScreen.kt`, `android/app/src/main/java/dev/desx/ui/SettingsScreen.kt` |

Keeps desktop audio on the best connected output: Bluetooth first, then USB, then 3.5 mm wired headphones (detected
through ALSA jack sense). The daemon monitors the live PipeWire graph natively via `pipewire-rs`
(`linux/mconnect/src/actions/pipewire_monitor.rs`) with zero continuous `pactl` polling and pushes state snapshots over
a coalesced `tokio::sync::watch` channel.

## Detection

The native PipeWire registry listener tracks `Audio/Sink` nodes, `Audio/Device` `EnumRoute`/`Route` params, and
`Metadata` (`default` / `default.audio.sink`) — falling back to `pactl` only for explicit on-demand commands when the
PipeWire monitor thread is disconnected:

| Type | Signal |
|---|---|
| Bluetooth | `device.bus = "bluetooth"`, `device.api = "bluez5"`, `api.bluez5.connection = "connected"`, or a `bluez_output.*` name |
| USB | `device.bus = "usb"` or an `alsa_output.usb-*` name |
| Wired | Output `EnumRoute` param containing `headphone` with `SPA_PARAM_AVAILABILITY_yes` |

Priority: **Bluetooth > USB > wired**. The first match wins.

## Event-Driven Routing & Manual Override Preservation

`audio_router::run_audio_router_worker()` reacts immediately when PipeWire reports graph changes (`watch::Receiver::changed()`):

1. Compute the preferred target device and current default sink from the `AudioGraphSnapshot`.
2. Track `last_seen_target_key` (`(sink_name, port)`): auto-route **only when a new target connects or becomes available** (or on explicit `Route Now` / toggle).
3. Switch default sink natively via `Metadata::set_property("default.audio.sink")` (falling back to `pactl set-default-sink` only if unavailable); switch wired headphone port via `pactl set-sink-port` only when required.
4. Publish `AudioRoutingStatus` to `StateWatchers::publish_audio_routing()`.

If you manually switch the default sink in `pavucontrol`/DMS while a headset stays connected, MConnect respects that manual choice until the device disconnects and reconnects (or you tap **Route Now**).

Toggling **Auto Audio Routing** persists `[audio_router].enabled` atomically to `config.toml` (loaded on daemon startup). Explicit commands (`audio_auto_route_toggle`, `audio_route_device_now`, `audio_auto_route_get_state`) run on demand.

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

- **`Settings → Audio`:** **Auto audio routing**, **Mute PC speakers**, and **Auto-bridge with headset** toggles.
- **`ControlScreen`:** 3-state Audio Routing cycle tile (`Audio off` → `PC → phone` → `Phone → PC`) plus an inline warning banner when `status == "awaiting_projection"` to grant `MediaProjection` permission.
- *(Legacy v1 `BluetoothAudioCard.kt` with **Route Now** remains unused in the repo.)*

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

## Bidirectional Wireless Audio Bridge (`audio_bridge_*`)

In addition to switching the PC's default output sink among locally attached headsets, MConnect includes an event-driven **Wireless Audio Bridge** (`linux/mconnect/src/actions/audio_bridge.rs`, `android/app/src/main/java/dev/desx/audio/{HeadsetMonitor,PcAudioPlayer,PhonePlaybackStreamer}.kt`, `ControlScreen.kt`, `SettingsScreen.kt`) that streams **48 kHz stereo Opus (20 ms, default 96 kbps)** over the existing authenticated WSS connection:

| PC Headset | Phone Headset | Auto-Bridge Policy (`auto_enabled = true`) |
| :--- | :--- | :--- |
| None | Connected | Auto-starts **`pc_to_phone`** (`0x02` frames, no OS prompt) |
| Connected | None | Auto-starts **`phone_to_pc`** (`0x03` frames) if `MediaProjection` is ready; otherwise shows 1-tap approval (`awaiting_projection`) |
| Connected | Connected | Stays **local** (`off`) |
| None | None | Stays **local** (`off`) |

- **PC speaker muting (`mute_pc_speakers = true`, default):** creates a temporary PipeWire null-sink (`mconnect_phone_speaker`), switches the PC default sink to it, captures `mconnect_phone_speaker.monitor` via `parec`, and automatically restores the previous default sink and unloads the module on stop, disconnect, or `SIGTERM`.
- **Phone → PC OS limits:** Android requires `MediaProjection` user consent per session (`AudioPlaybackCapture`, API 29+). Apps opting out via `ALLOW_CAPTURE_BY_NONE` (DRM streaming) produce silence. MConnect excludes its own UID (`excludeUid(Process.myUid())`) to prevent feedback loops.
- **Manual override:** Tapping `Off`, `PC → Phone`, or `Phone → PC` pins that choice until the headset topology changes (or Auto-Bridge is toggled back on).

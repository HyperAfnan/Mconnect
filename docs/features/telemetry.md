# System Telemetry

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | `8d0bfe8`, 2026-12-26 |
| **Source of truth** | `linux/mconnect/src/actions/metrics.rs`, `linux/mconnect/src/server.rs`, `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt`, `android/app/src/main/java/dev/desx/ui/sheets/SystemMetricsSheet.kt` |

Live RAM telemetry from the desktop: a percentage badge in the deck header and a bottom sheet listing the highest
memory consumers.

## Payload

`system_metrics` event, every 3 seconds while a client is connected:

```json
{
  "event_type": "system_metrics",
  "data": {
    "ram_total_mb": 15820,
    "ram_used_mb": 8450,
    "ram_percent": 53.4,
    "high_memory_warning": false,
    "tasks": [
      { "pid": 203008, "name": "Discord", "rss_mb": 780, "percent": 4.9 }
    ]
  }
}
```

- Source: `/proc/meminfo` (`MemTotal`, `MemAvailable`); used = total − available.
- `high_memory_warning` is `ram_percent > 90.0`.
- `tasks` is the top 10 by resident memory, produced by the scanner described in
  [`process-manager.md`](./process-manager.md).

## Cadence and cost

- The metrics broadcaster runs every 3 seconds and gates polling on `broadcast::Sender::receiver_count() > 0`.
- **Current caveat:** Because `server.rs` subscribes to `event_tx` before authentication completes, an open
  **unauthenticated** WebSocket connection also increments `receiver_count()` and triggers the 3-second host metrics,
  OBS, and Discord polling loop (though events are only sent to authenticated sessions). Gating subscription on auth is
  tracked in [#37](https://github.com/HyperAfnan/Mconnect/issues/37) and [#91](https://github.com/HyperAfnan/Mconnect/issues/91).
- The same tick also carries OBS state, Discord VC state, and the cached audio-routing state. A slow OBS query delays
  the tick (see [`obs-studio.md`](./obs-studio.md)).

## UI behaviour

- Header badge: `RAM 53.4% ▾`, accented normally and red when `high_memory_warning` is set.
- Tapping the badge opens `SystemMetricsSheet` with the task list and a per-process **End** button.
- Process kill results are shown in a snackbar; killed PIDs are hidden locally until the next event.

## Failure modes

| Symptom | Cause | Check |
|---|---|---|
| Badge never appears | No metrics event received | `journalctl` for `system_metrics`; connection status |
| Values frozen | Socket stalled (blocking daemon work, dead consumer) | `journalctl`, `ss`, daemon CPU |
| Metrics stop while backgrounded | Foreground service not running / Doze | `dumpsys activity services dev.desx` |
| Task list empty | All processes below the 20 MB reporting threshold | See process manager |

## Verification

```bash
# Watch the daemon produce a tick
journalctl --user -u mconnect -f | grep -i metrics

# Compare with the host
free -m
```

## Related

- [`process-manager.md`](./process-manager.md)
- [`../../protocol/v1.md`](../../protocol/v1.md)
- [`../architecture.md`](../architecture.md)

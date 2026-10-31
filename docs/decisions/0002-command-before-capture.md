# 0002 — Command-before-capture for microphone start

| | |
|---|---|
| **Status** | Accepted |
| **Date** | 2026-10-30 |
| **Deciders** | Project maintainers |

## Context

The client originally started `AudioRecord` and *then* sent `discord_mic_start`. If the daemon rejected the command
(no `pactl`, module load failure, not connected) or the result timed out, the phone kept capturing into a socket the
daemon ignored. Because the UI button keyed off daemon state, the user often had no way to stop it.

The foregound service must also be promoted to the microphone type *before* capture begins, which imposes ordering on
the client side.

## Decision

Make microphone start transactional:

1. The foreground service is promoted to `connectedDevice|microphone` first.
2. The client sends `discord_mic_start` and waits for a successful `result`.
3. Only then does `PhoneMicStreamer.startStreaming()` run.
4. Every failure undoes the other side:
   - daemon rejected/timed out → send `discord_mic_stop` (idempotent; commands are processed sequentially, so a late
     start is cleaned up);
   - daemon accepted but local capture failed → send `discord_mic_stop`;
   - superseded by a newer start/stop → the stale callback does nothing.

A generation counter plus a `micWanted` flag makes On/Off/On races converge deterministically.

## Consequences

**Positive**

- No hidden capture when the desktop could not accept the stream.
- The daemon and phone agree about `is_mic_active` in every failure path.
- Rapid toggles cannot leave the two sides inverted.

**Negative**

- Capture starts one command round-trip later (tens of ms on LAN; the daemon mic outputs silence meanwhile).
- The start API becomes asynchronous, so the service must handle a callback and demote itself on failure.
- A lost result with a daemon that actually started relies on the explicit stop for cleanup.

## Alternatives considered

- **Start optimistically and stop on failure:** preserves latency but reintroduces the hidden-capture window. Rejected.
- **Start capture after a fixed delay:** arbitrary and still wrong on timeout. Rejected.

# 0001 — App-scoped session owned by a thin foreground service

| | |
|---|---|
| **Status** | Accepted |
| **Date** | 2026-10-30 |
| **Deciders** | Project maintainers |

## Context

The connection, microphone, and pairing state originally lived in `MainActivity`. Any configuration change destroyed
the Activity, which disconnected the socket and could strand a live `AudioRecord`. The same structure made background
operation impossible: with `targetSdk 34`, an Activity-scoped app is muted and frozen as soon as it leaves the
foreground.

The state needed to outlive the Activity, but the service must not own audio state, or a service restart would silently
drop a live microphone.

## Decision

Introduce two layers:

- `DesxApp` owns a `DeckSession` for the process lifetime. `DeckSession` constructs and owns `PairingManager`,
  `DeckLayoutManager`, `DeckConnectionManager`, and the microphone streamer.
- `DeckService` is a thin foreground anchor. It holds the partial wake lock, promotes its foreground type to
  `microphone` while streaming, and posts the ongoing notification. It reads state from `DeckSession`; it does not own
  any audio objects.

Activities only hold references to `DeckSession` and never tear it down.

## Consequences

**Positive**

- Rotation preserves the socket and the mic state.
- Background capture and the reconnect loop survive Doze and process freezing.
- One place to reason about connection/audio lifetime.

**Negative**

- A persistent notification while connected.
- The service and session must be kept in sync manually (actions and a state collector).
- The process-scoped object keeps an OkHttp client and coroutine scope alive for the app's lifetime.

## Alternatives considered

- **Bound service with a Binder:** idiomatic, but adds bind/unbind lifecycle, AIDL/Binder plumbing, and still needs
  the same FGS behavior. Rejected as more code for the same result.
- **ViewModel:** survives configuration changes but not backgrounding or process-level service needs. Rejected.
- **Activity-scoped with `configChanges` in the manifest:** does not address background operation. Rejected.

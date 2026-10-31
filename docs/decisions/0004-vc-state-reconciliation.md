# 0004 — Daemon-owned Discord VC reconciliation with a grace period

| | |
|---|---|
| **Status** | Accepted |
| **Date** | 2026-10-30 |
| **Deciders** | Project maintainers |

## Context

The daemon observed Discord state but never acted on it. Leaving a voice channel with the phone mic on or a recording
running left `ffmpeg` capturing the sink monitor forever and kept the virtual microphone installed. The phone also kept
streaming into a dead channel, and the UI hid the stop controls as soon as `in_vc` went false.

A purely reactive design is also unsafe: Discord recreates its `recStream` during device changes, so a single
"not in a VC" poll is not evidence that the call ended.

## Decision

The daemon owns reconciliation:

- `reconcile_state(in_vc)` runs once per 3-second metrics tick.
- It records the last poll that saw an active VC. After **10 seconds** of continuous absence it stops the recording
  first, then the phone mic.
- `note_activity_started()` registers a VC that was already active when capture started, so joining and leaving within
  one tick is still detected.
- On client disconnect, `reconcile_client_disconnect()` stops both; the recording is stopped without attempting to sync
  to an absent phone, and remaining segments are kept on disk.
- Reconciliation runs before the OBS probe so a hung OBS connection cannot delay teardown.
- The client mirrors this defensively: it releases local capture when the daemon reports `is_mic_active: false`, and
  after a 10-second absent-VC window sends explicit stop commands as a fallback. The Discord card stays visible while a
  mic or recording is still active.

## Consequences

**Positive**

- Leaving a call no longer strands desktop or phone capture.
- A brief Discord reconnect does not cut the mic.
- Phone and daemon converge even if one side's event is lost.

**Negative**

- Up to ~13 seconds between leaving and capture stopping.
- Two places implement the policy (daemon authoritative, client defensive).
- Reconciliation runs inside the metrics task and can delay a tick while ffmpeg shuts down.

## Alternatives considered

- **React to a single `in_vc == false` poll:** cuts the mic on ordinary device changes. Rejected.
- **Client-only stop:** cannot unload the desktop modules if the phone is gone. Rejected.
- **Daemon-only stop:** leaves the phone's `AudioRecord` live with no UI. Rejected.
- **Watch Discord D-Bus events:** more precise, but a larger integration surface; the 3-second poll is already in
  place. Deferred.

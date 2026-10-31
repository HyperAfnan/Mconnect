# Testing

| | |
|---|---|
| **Audience** | Contributors |
| **Status** | Partial |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `linux/deckd/src/**/*.rs` test modules, `docs/development.md` |

What is tested, what can be run safely, and the manual matrix that covers the rest.

> **Status: Partial.** The daemon has a meaningful unit-test suite; the Android app has none, and several daemon tests
> depend on live audio hardware.

## Test pyramid

| Layer | Covered | Notes |
|---|---|---|
| Rust unit tests | Parsing, jitter buffer, protocol classification, routing selection, config | Mostly hermetic |
| Rust hardware tests | Phone-mic module lifecycle, Discord detection, OBS state | Require PipeWire/OBS; must not run casually |
| Android unit tests | None | No `test/` sources |
| Android instrumentation | None | No `androidTest/` sources |
| End-to-end | Manual | See the QA matrix |

## Running the daemon tests safely

The full `cargo test` suite includes tests that call `start_phone_mic()` (loads PipeWire modules, sets `desx_mic` as
the default source, spawns `pacat`) and test OBS against a live instance. Run filtered subsets instead:

```bash
cd linux/deckd

cargo test jitter_buffer          # buffer semantics + deadlock stress test
cargo test classify_frame         # wire-prefix routing
cargo test test_vc_               # VC grace window + tracker
cargo test test_target_           # audio routing selection/parsing
cargo test test_parse_            # pactl parsers
cargo test test_default_          # config defaults
```

Hardware-dependent tests (avoid unless you intend to exercise audio):

- `actions::discord::tests::test_phone_mic_lifecycle`
- `actions::discord::tests::test_detect_discord_state`
- `actions::discord::tests::test_opus_frame_decoding_to_jitter_buffer` (uses globals; harmless but mutates state)
- `actions::obs::tests::test_query_obs_state_live`

If a hardware test panics between start and stop it can leave `desx_mic` installed. Recover with the commands in
[`operations.md`](./operations.md#recovery-playbooks).

## Manual QA matrix

Run before a release or after touching the relevant subsystem.

### Connectivity

| Case | Expected |
|---|---|
| Fresh pair via QR | Device appears as PAIRED, deck opens |
| Expired QR | Clear rejection, can regenerate |
| Daemon restart while connected | Phone reconnects automatically |
| Wi-Fi off/on | Reconnects within the backoff window |
| Second, unpaired phone | Rejected with `auth_error` |
| Revoke + restart daemon | Old phone rejected |

### Deck features

| Case | Expected |
|---|---|
| Volume/mute tiles | Host volume changes, success feedback |
| Browser/terminal/lock | Correct app/window action |
| RAM badge and sheet | Values match `free -m`; End kills the process |
| OBS scenes/sources/record | OBS state changes; UI follows within ~3 s |
| Audio routing | Plugging headphones routes within 5 s |
| Process kill protections | `systemd`, `deckd`, PID 1 refused |

### Phone microphone

| Case | Expected |
|---|---|
| Normal start | Daemon logs `Phone microphone activated`, then decoded frames with non-zero RMS |
| Permission denied | Toast, no capture, no `desx_mic` module |
| Daemon unreachable | Command timeout, no local capture |
| Background the app | Capture continues; notification shows "Microphone streaming" |
| Rotate the device | Capture continues, no duplicate recorder |
| Disconnect | Capture released, `desx_mic` removed |
| Swipe from Recents | Mic released, deck stays connected |
| Force-idle / screen off | Capture and socket survive (wake lock) |
| Leave the VC | Mic and recording stop within ~10–13 s |
| Stall the recorder (revoke permission mid-stream) | Capture stops, error surfaced, CPU returns to idle |

### Recording

| Case | Expected |
|---|---|
| Record with mic off | Desk audio only, file in `Recordings/desx/` |
| Toggle mic mid-recording | Stream restarts, segment numbering contiguous |
| Leave VC while recording | Stops automatically, final file saved |
| Disconnect while recording | Daemon stops, segments kept in `/tmp` |
| Playback | Single continuous file, no EOS cut at 10 s |

## Performance budgets

| Metric | Target | How to measure |
|---|---|---|
| Daemon idle RSS | < 20 MB | `ps -o rss= -p $(pidof deckd)` |
| Idle CPU | near zero with no client | `pidstat -p $(pidof deckd) 1` |
| Phone mic bandwidth | ~48 kbps + framing | Interface counters / daemon logs |
| Jitter-buffer latency | 60–160 ms | `queued_chunks` in the journal |
| Reconnect | ≤ 30 s cap, typically seconds | Journal timestamps |

## Automation ideas

- Add the docs audit (links, stale claims, command/event catalogues) to CI.
- Add a protocol conformance test that runs the daemon against a scripted client.
- Add an Android `JUnit` test for `reconcileDiscordState` state transitions by extracting the pure timing logic.
- Split hardware tests behind a `--features hardware-tests` flag or `#[ignore]`.

## Related

- [`development.md`](./development.md)
- [`operations.md`](./operations.md)
- [`audio.md`](./audio.md)

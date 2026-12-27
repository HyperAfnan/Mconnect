# Discord Call Recording

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | `8d0bfe8`, 2026-12-26 |
| **Source of truth** | `linux/mconnect/src/actions/discord.rs`, `android/app/src/main/java/dev/desx/audio/OggOpusStitcher.kt`, `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt` |

Records a Discord voice channel on the desktop, streams it to the phone in 10-second segments, and assembles a single
`.opus` file in the phone's `Recordings/MConnect/` directory.

## Detection

A VC is considered active when `pactl list source-outputs` contains a `recStream` owned by Discord that is not
corked. The channel title is read from the Niri window list. Detection runs every 3 seconds as part of the metrics
tick.

The detection is heuristic: if Discord renames its capture stream, the card will not appear.

## Recording flow

```mermaid
sequenceDiagram
    participant P as Phone
    participant D as mconnect
    participant F as ffmpeg
    participant S as Phone storage
    P->>D: discord_record_toggle
    D->>F: spawn segmented capture (10 s, libopus 64k)
    loop every 10 s
        F->>D: chunk_%04d.opus
        D->>P: discord_recording_chunk (base64, is_last=false)
        P->>S: write chunk to cacheDir/recording_chunks/<session>/
        P->>D: discord_chunk_ack
        D->>D: validate & delete desktop chunk
    end
    P->>D: discord_record_toggle (stop)
    D->>F: 'q' to stdin
    D->>P: remaining chunks, final one is_last=true
    P->>S: stitch → Recordings/MConnect/Discord_Call_<session>.opus
```

### Inputs

- `@DEFAULT_SINK@.monitor` — desktop output (Discord voices, music, game audio).
- `desx_mic` — the phone microphone, **only when the phone mic is active**.
- Mixed with `amix=inputs=2:duration=longest:dropout_transition=0:normalize=0` so neither side is attenuated.
- The laptop's own microphone is never captured.

If the dual-input spawn fails, the daemon falls back to sink-monitor only.

### Segmentation and sync

- `ffmpeg -f segment -segment_time 10 -segment_start_number <n> -reset_timestamps 1`.
- Toggling the phone mic during a recording finalizes ffmpeg and restarts it on the next segment number, preserving
  contiguity.
- The dispatcher polls once per second and sends segment N once segment N+1 exists (N is complete). A segment is
  marked sent with its SHA-256 digest in `sent_chunks` **only after at least one subscriber accepted the
  `discord_recording_chunk` broadcast**; if no client is listening the claim is rolled back so the same chunk is
  retried by the next dispatcher tick or the stop-time flush.
- Recording lifecycle transitions (start, stop, stream switch) are serialized by a dedicated lifecycle mutex. A
  stop captures the active session ID before any await and finalizes only that session; a start racing the stop
  waits for the stop to finish, so the newer session is never stolen, marked `is_last`, or finalized early.
- Stopping waits for the dispatcher to exit and sends only **unsent** chunks sorted numerically by index; the highest index is marked `is_last` (or emits a lightweight empty completion marker if every file was already sent).
- The phone verifies `sha256` and acknowledges each segment with its computed digest; the daemon validates session state, digest match, and non-symlink containment before deleting it immediately. If the phone is disconnected, the remaining segments stay in `$XDG_STATE_HOME/mconnect/recordings/<session>/` (`0700`) and the notification prints that path.

### Stitching

`OggOpusStitcher`:
1. Stages unified output to a temporary cache file first so mid-stream unification failures never corrupt MediaStore output with partial pages before raw-concat fallback.
2. Keeps `OpusHead`/`OpusTags` from the first chunk, drops them from the rest.
3. Rewrites the Ogg serial to the first chunk's serial.
4. Continues page sequence numbers and offsets granule positions by the preceding duration.
5. Clears intermediate EOS flags; stamps EOS only on the last page.
6. Recomputes the Ogg CRC-32 for every rewritten page.
7. Writes through MediaStore to `Recordings/MConnect/Discord_Call_<session>.opus` (cached chunks live in `context.cacheDir/recording_chunks/<session>/`). If raw concatenation fallback was used, source chunks are retained and a warning is surfaced instead of deleting them.

## Stopping automatically

- **VC ends:** after 10 seconds of continuous absence the daemon stops the recording and then the phone mic; the next
  state event carries `is_recording:false` and `is_mic_active:false`.
- **Phone disconnects:** the daemon stops the recording without trying to sync, keeps the segments on disk, and stops
  the mic.
- **Daemon shutdown (`SIGINT`/`SIGTERM`):** `main.rs` calls `DiscordService::shutdown()` before aborting background
  tasks. Any active recording is finalized with desktop sync disabled (segments stay under
  `$XDG_STATE_HOME/mconnect/recordings/<session>/` and the notification prints the path), the phone mic is stopped
  and the previous default source restored, and the `ffmpeg`/`pacat` children are killed and reaped (`kill_on_drop`
  is also set on both children).
- **Explicit stop** is always available from the card while a recording is active.

## Failure modes

| Symptom | Cause | Check |
|---|---|---|
| Card missing in a call | `recStream` not detected | `pactl list source-outputs \| grep -A2 Discord` |
| Silent recording | Sink muted or wrong ffmpeg input | journal `Spawning ffmpeg …`; `pactl list sinks` |
| Missing segments | Broadcast lag or phone Doze | journal `Broadcasting`; phone logcat `Saved recording chunk` |
| Missing segments after late connect | Chunks completed while no client was listening stay unsent and are retried on the next tick / stop flush | journal `Recording segment not accepted by any client` |
| No final file | Stitch failure | logcat `OggOpusStitcher` |
| Recording continues after leaving | Reconciliation broken | journal `VC absent past grace period` |
| Segments accumulate on desktop | Phone never acked or SHA-256 mismatch | `ls ~/.local/state/mconnect/recordings` |

## Verification

```bash
# Watch segment production and delivery
journalctl --user -u mconnect -f | grep -E "segment|Spawning ffmpeg|finalized"

# Inspect the result on the phone
adb shell ls -l /sdcard/Recordings/MConnect/
ffprobe -hide_banner /path/to/Discord_Call_*.opus
```

## Related

- [`../audio.md`](../audio.md)
- [`../decisions/0004-vc-state-reconciliation.md`](../decisions/0004-vc-state-reconciliation.md)
- [`../decisions/0005-chunked-recording-sync.md`](../decisions/0005-chunked-recording-sync.md)
- [`../../protocol/v1.md`](../../protocol/v1.md)

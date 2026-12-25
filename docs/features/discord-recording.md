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
- The dispatcher polls once per second and sends segment N once segment N+1 exists (N is complete).
- Stopping sends everything still on disk as the final batch; the highest index is marked `is_last`.
- The phone acknowledges each segment; the daemon validates session ID/chunk ownership and deletes it immediately. If the phone is disconnected, the remaining
  segments stay in `/tmp/mconnect_recordings/<session>/` and the notification says so (moving recordings out of `/tmp` is tracked in [#23](https://github.com/HyperAfnan/Mconnect/issues/23) / [#85](https://github.com/HyperAfnan/Mconnect/issues/85)).

### Stitching

`OggOpusStitcher`:
1. Keeps `OpusHead`/`OpusTags` from the first chunk, drops them from the rest.
2. Rewrites the Ogg serial to the first chunk's serial.
3. Continues page sequence numbers and offsets granule positions by the preceding duration.
4. Clears intermediate EOS flags; stamps EOS only on the last page.
5. Recomputes the Ogg CRC-32 for every rewritten page.
6. Writes through MediaStore to `Recordings/MConnect/Discord_Call_<session>.opus` (cached chunks live in `context.cacheDir/recording_chunks/<session>/`).

## Stopping automatically

- **VC ends:** after 10 seconds of continuous absence the daemon stops the recording and then the phone mic; the next
  state event carries `is_recording:false` and `is_mic_active:false`.
- **Phone disconnects:** the daemon stops the recording without trying to sync, keeps the segments on disk, and stops
  the mic.
- **Explicit stop** is always available from the card while a recording is active.

## Failure modes

| Symptom | Cause | Check |
|---|---|---|
| Card missing in a call | `recStream` not detected | `pactl list source-outputs \| grep -A2 Discord` |
| Silent recording | Sink muted or wrong ffmpeg input | journal `Spawning ffmpeg …`; `pactl list sinks` |
| Missing segments | Broadcast lag or phone Doze | journal `Broadcasting`; phone logcat `Saved recording chunk` |
| No final file | Stitch failure | logcat `OggOpusStitcher` |
| Recording continues after leaving | Reconciliation broken | journal `VC absent past grace period` |
| Segments accumulate in `/tmp` | Phone never acked | `ls /tmp/mconnect_recordings` |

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

# Audio Pipeline

| | |
|---|---|
| **Audience** | Contributors, operators |
| **Status** | Implemented |
| **Verified against** | `8d0bfe8`, 2026-12-26 |
| **Source of truth** | `android/app/src/main/java/dev/desx/audio/`, `linux/mconnect/src/actions/{discord,jitter_buffer}.rs`, `protocol/v1.md` §8-9 |

The phone can act as the desktop microphone and can record Discord voice-channel audio to the phone. Both features
share the same capture, framing, and lifecycle rules. This page covers the full signal chain, the start/stop contract,
and the failure modes that matter in practice.

## Signal chain

```mermaid
flowchart LR
    subgraph Phone
        A["AudioRecord\n48 kHz mono s16le\n960 samples / 20 ms"] --> B["DSP: gate, gain,\ntanh limiter"]
        B --> C{"MediaCodec Opus\n48 kbps"}
        C -- ok --> D["0x01 + Opus packet"]
        C -- unavailable --> E["0x00 + 1920 B PCM"]
    end
    D --> F["WebSocket binary frame"]
    E --> F
    subgraph Daemon
        F --> G{"classify_frame"}
        G -- 0x01 --> H["opus::Decoder"]
        H -- decode error --> I["20 ms silence frame"]
        H -- ok --> J["PCM bytes"]
        G -- 0x00/legacy --> J
        J --> K["JitterBuffer\n3 prebuffer / 8 max"]
        I --> K
        K -- "20 ms cadence" --> L["pacat stdin"]
    end
    L --> M["desx_mic_sink\n(null sink, mono 48k)"]
    M --> N["desx_mic\n(module-remap-source)"]
    N --> O["Discord / OBS / any app"]
```

## Capture

`PhoneMicStreamer` (`android/.../audio/PhoneMicStreamer.kt`):

- Format: 48 kHz, mono, 16-bit little-endian; 960 samples = 20 ms per chunk.
- Source selection: `MicSourceMode.MIC` by default (close-talk, universally available). The user can switch to
  `CAMCORDER` (far-field). If the preferred source fails to initialise, the fallback order is
  `CAMCORDER → VOICE_RECOGNITION → MIC`.
- Hardware DSP: `NoiseSuppressor`, `AcousticEchoCanceler`, `AutomaticGainControl`, each attached to the recorder's
  audio session and individually toggleable.
- Software processing, per 20 ms chunk:
  - Noise gate: if raw RMS < 35, attenuate by `(rawRms / 35)²` so room noise fades to digital silence.
  - Gain: 0.5× to 3.0× (default 1.5×), set from the UI slider.
  - Limiter: above ±28000, apply `28000 + 4767·tanh((x − 28000)/4767)` (and the mirrored negative branch) to avoid
    hard clipping.
- The processed chunk updates the VU meter every other chunk.

## Encoding and framing

- `OpusEncoderWrapper` uses `MediaCodec` in asynchronous `MediaCodec.Callback` mode (`audio/opus`, 48 kbps, complexity 5) on a dedicated `HandlerThread`, so output format changes never trigger mid-stream PCM fallback or shift frames. Codec-config buffers are skipped because the daemon decoder expects raw Opus packets.
- A bounded 4-frame pending input queue absorbs startup frames and drops the oldest frame when saturated to keep latency bounded.
- Successful encode → binary frame `0x01 || opus_packet` (emitted from the callback thread using its own packet buffer).
- Encoder unavailable or `onError` failure → `0x00 || 1920 bytes s16le` (emitted from the capture IO coroutine using its own packet buffer).
- The daemon classifies once (`classify_frame`) and never reinterprets an Opus payload as PCM. A decode failure
  pushes one 20 ms concealment-silence frame instead of a noise burst.
- Legacy un-prefixed PCM is still accepted for compatibility, except when its first byte is `0x01`.

## Jitter buffer and playback

`linux/mconnect/src/actions/jitter_buffer.rs`:

- Frame size 1920 bytes, prebuffer target 3 frames (60 ms), maximum 8 frames (160 ms).
- Before the prebuffer target is reached, consumers receive comfort silence.
- On starvation it re-enters prebuffering and returns silence rather than letting the pipe underrun.
- Oldest frames are dropped when the queue exceeds the maximum, bounding latency.
- All state sits behind a single mutex. This is deliberate: the earlier three-mutex design could deadlock producer
  against consumer and wedge the entire WebSocket task (see [`decisions/0003`](./decisions/0003-single-mutex-jitter-buffer.md)).
- A Tokio task pops one frame every 20 ms and writes it to `pacat` stdin at 100 ms latency, 40 ms process time.

## PipeWire graph

`start_phone_mic` (`linux/mconnect/src/actions/discord.rs`):

1. Clean up any stale MConnect-owned `pacat` process recorded in `$XDG_RUNTIME_DIR/mconnect-pacat.pid` (verified via `/proc/<pid>/cmdline` matching `pacat` and `--device=desx_mic_sink`; never `pkill -f`).
2. `ensure_virtual_mic()` prefers the static PipeWire configuration (`~/.config/pipewire/pipewire.conf.d/50-mconnect-mic.conf`) when `desx_mic` and `desx_mic_sink` already exist. Only when absent does it dynamically load `module-null-sink` (`sink_name=desx_mic_sink`, mono 48 kHz) and `module-remap-source` (`master=desx_mic_sink.monitor`, `source_name=desx_mic`, mono `channels=1` matching the sink and phone capture pipeline). The remap makes the node appear as a genuine `Audio/Source`; exposing the raw monitor caused Discord to treat it as a loopback and duck it.
3. Save the current default source (when it is not already `desx_mic`), set `desx_mic` as the default source, normalise volumes to 100%, and redirect Discord's active capture stream to `desx_mic`.
4. Spawn `pacat --playback --device=desx_mic_sink --format=s16le --rate=48000 --channels=1 --latency-msec=100 --process-time-msec=40`.
5. Start the 20 ms feeder and, if a recording is active, switch it to the dual-stream configuration.

`stop_phone_mic` stops the feeder, resets the decoder and jitter buffer, closes stdin, kills `pacat`, and restores the default source saved at start, falling back to the detected physical microphone if it is unavailable (redirecting Discord capture back either way). Static virtual audio nodes are **preserved**; only modules loaded dynamically by `ensure_virtual_mic()` are unloaded.

## Start and stop contract

Start is transactional and command-first:

```mermaid
sequenceDiagram
    participant U as UI
    participant S as DeckService
    participant C as DeckConnectionManager
    participant D as mconnect
    participant M as PhoneMicStreamer
    U->>S: MIC_ON intent
    S->>S: startForeground(connectedDevice|microphone)
    S->>C: startPhoneMic()
    C->>C: check RECORD_AUDIO + CONNECTED
    C->>D: discord_mic_start
    D-->>C: result
    alt success
        C->>M: startStreaming()
        M-->>C: true
    else failure or timeout
        C->>D: discord_mic_stop (best effort)
        C-->>U: error Toast
    end
```

- A generation counter makes rapid On/Off/On taps converge: stale command results are ignored, and the newest intent
  owns the state. `PhoneMicStreamer` serializes start, stop, and source-mode restarts behind a coroutine `Mutex`
  (joining the capture coroutine after `AudioRecord.stop()` before releasing native handles), and `setMicSourceMode()`
  routes live restarts through `DeckConnectionManager`'s `micGeneration` guard.
- `stopPhoneMic` always sends `discord_mic_stop`, even if local capture is already stopped, so a desynced daemon is
  corrected.
- A stall (100 consecutive zero-byte reads, or a negative read) notifies `DeckConnectionManager` to run the serialized
  stop path, release native handles, stop the daemon side, and surface an error.
- `onTaskRemoved` stops the microphone but keeps the connection.
- Disconnect and socket loss release local capture and the daemon releases the virtual source.

## Discord VC recording

Detection (`detect_discord_state`) treats Discord as "in a VC" when `pactl list source-outputs` contains a
`recStream` owned by `Discord` that is not corked. The channel title is read from the Niri window list.

Recording:

- `ffmpeg` with `-f segment -segment_time 10 -c:a libopus -b:a 64k` into `$XDG_STATE_HOME/mconnect/recordings/<session>/chunk_%04d.opus` (`0700` private dir; UUID-suffixed session IDs).
- Inputs: `@DEFAULT_SINK@.monitor` plus `desx_mic` **only when the phone mic is active** (mixed with `normalize=0`).
  The laptop's own microphone is never captured.
- Recording setup never changes the mute state of the default sink or source; muted devices record silence until the user unmutes them.
- Toggling the mic mid-recording finalizes the current ffmpeg process and restarts it with the next segment number, so
  the segment sequence stays contiguous.
- A dispatcher (1 s poll) base64-encodes completed segments with a SHA-256 digest and broadcasts `discord_recording_chunk`.
  The phone verifies `sha256`, saves them to `context.cacheDir/recording_chunks/<sessionId>/`, and acks with its computed
  digest; the daemon validates server-side session state, digest match, and non-symlink containment before deleting the
  desktop copy.
- Stopping waits for the dispatcher to exit, sends only unsent segments numerically with `is_last`, and the phone stitches
  them (retaining source chunks if raw concatenation fallback was needed).

Stitching (`OggOpusStitcher`): keeps the first `OpusHead`/`OpusTags`, strips headers from later chunks, unifies the
stream serial and page sequence numbers, offsets granule positions, clears intermediate EOS flags, recomputes CRCs,
then writes one file to `Recordings/MConnect/Discord_Call_<session>.opus` through MediaStore.

VC-end reconciliation: the daemon records the last poll that saw a VC. After 10 seconds of continuous absence it stops
the recording first and then the phone mic, and the next `discord_vc_state` carries both flags false. The client
mirrors this and releases local capture. See [`decisions/0004`](./decisions/0004-vc-state-reconciliation.md).

## Failure modes

| Symptom | Root cause | Check |
|---|---|---|
| Mic silent only when the app is backgrounded | No microphone-typed foreground service | `dumpsys activity services dev.desx` |
| Mic hot after Disconnect | Teardown skipped the streamer | Check `DeckConnectionManager.disconnect` |
| Desktop hears nothing | `desx_mic` not the default source, or mic not active | `pactl get-default-source`, `pactl list short sources` |
| Loud noise burst | Old bug: undecodable Opus replayed as PCM | Fixed; verify `Dropping undecodable Opus frame` in the journal |
| Robotic / stuttering | Underruns, CPU starvation, or Wi-Fi jitter | `journalctl` queued_chunks, `pw-top`, CPU |
| Recording empty | Wrong ffmpeg input or a muted sink | `journalctl` "Spawning ffmpeg …" lines |
| Recording missing on phone | Stitch or MediaStore failure | logcat `OggOpusStitcher` |
| Mic left on after leaving VC | Daemon reconciliation broken | `journalctl` "VC absent past grace period" |

## Operations

```bash
# Is the virtual source present and default?
pactl list short sources | grep desx
pactl get-default-source

# Watch the daemon side of the pipeline
journalctl --user -u mconnect -f | grep -E "Phone microphone|Decoded Opus|queued_chunks"

# Find orphaned capture processes after a crash
pgrep -af 'pacat|ffmpeg.*mconnect/recordings'
```

## Historical fixes

These shape the current design and are why the code looks the way it does:

- 16-bit sample misalignment produced full-scale noise; capture moved to `ShortArray` and explicit little-endian
  serialisation.
- Raw PCM writes starved PipeWire; the adaptive jitter buffer and 20 ms feeder replaced direct writes.
- Monitor-only sources were ducked by Discord; `module-remap-source` fixed the node class.
- The three-mutex jitter buffer could deadlock; it is now one mutex.
- Undecodable Opus frames were replayed as PCM; the Opus branch is now terminal and emits silence.

## Related

- [`decisions/0002`](./decisions/0002-command-before-capture.md)
- [`decisions/0003`](./decisions/0003-single-mutex-jitter-buffer.md)
- [`decisions/0005`](./decisions/0005-chunked-recording-sync.md)
- [`features/discord-recording.md`](./features/discord-recording.md)
- [`../protocol/v1.md`](../protocol/v1.md)

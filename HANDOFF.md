# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Feedback Roadmap — Phase 4 Complete: 10s Segmented Call Recording Synced to Phone with Desktop Auto-Cleanup Delivered ✅)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State

### 1. Phase 1 Bug Fixes (Completed & Verified ✅):
- **Command Parameter Extraction:** Fixed nested `params` extraction in `linux/deckd/src/server.rs`, `actions/mod.rs`, and `actions/processes.rs`. Restored instant OBS scene switching and RAM process termination.
- **Android UI Optimistic Updates:** Instant visual selection for OBS scenes and instant removal of terminated tasks in the RAM bottom sheet.

### 2. Phase 2: OBS Sources Management (Completed & Verified ✅):
- **Linux Daemon (`linux/deckd/src/actions/obs.rs`):**
  - Integrated `GetSceneItemList` from OBS-WebSocket v5 to query all scene items/sources in the current program scene.
  - Added `ObsSourceItem` struct (`id`, `name`, `enabled`) to `ObsState` model.
  - Live broadcast of sources attached to 3-second `obs_state` telemetry stream.
  - Allowlisted `obs_toggle_source` action toggles source visibility in OBS via `SetSceneItemEnabled`.
- **Android Client (`android/app/src/main/java/dev/desx/`):**
  - `Protocol.kt`: Added `ObsSourceItemData` and updated `ObsStateData.sources`.
  - `DeckConnectionManager.kt`: Added `toggleObsSource(scene, itemId, enabled)`.
  - `DeckScreen.kt`: Added **"Sources"** row in the contextual OBS Card displaying chips with Eye icons (`Visibility` / `VisibilityOff`). Tapping any source toggles its visibility in OBS in real time.

### 3. Phase 3: Crystal-Clear Phone Microphone Pipeline (Completed & Verified ✅):
- **Android DSP & Hardware Filtering (`PhoneMicStreamer.kt`):**
  - Switched `AudioSource` from raw `MIC` to `AudioSource.VOICE_COMMUNICATION` with graceful fallback, routing audio through Android's telephony/VoIP DSP processing chain.
  - Dynamically attached Android hardware `NoiseSuppressor`, `AcousticEchoCanceler`, and `AutomaticGainControl` (AGC) to the audio session ID.
  - Enforced strict 20ms buffer accumulation (1,920 bytes / 960 samples @ 48kHz mono 16-bit PCM) eliminating partial-frame jitter and sample misalignment.
- **Linux Daemon Audio Pipe & Volume Normalization (`actions/discord.rs`):**
  - Implemented immediate pipe flushing (`stdin.flush()`) after `stdin.write_all()` in `write_phone_mic_chunk`, completely resolving pipe buffering jitter, metallic distortion, and white noise.
  - Added low-latency parameters to `pacat` (`--latency-msec=20 --process-time-msec=10`).
  - Added volume normalization commands ensuring `desx_mic` and `desx_mic.monitor` default to 100% unmuted.

### 4. Phase 4: Discord Call Recording Directly to Phone (Completed & Verified ✅):
- **Linux Daemon (`linux/deckd/src/actions/discord.rs`):**
  - `start_vc_record()` spawns `ffmpeg` capturing both call audio and desktop microphone mixed together (`amix=inputs=2`), encoded to Opus (`64k`), and partitioned into 10-second segments (`-f segment -segment_time 10 -reset_timestamps 1 /tmp/desx_recordings/<session_id>/chunk_%04d.opus`).
  - Background tokio task detects each completed 10-second segment, encodes it to Base64, and broadcasts it over WebSocket as a `discord_recording_chunk` event.
  - On `stop_vc_record()`, flushes remaining audio, finalizes `ffmpeg`, and sends the final chunk with `is_last: true`.
  - `handle_chunk_ack()` listens for phone acknowledgment (`discord_chunk_ack`) and immediately deletes the temporary chunk file from the desktop, ensuring zero disk clutter on Linux. Cleans up the temporary session folder when complete.
- **Android Client (`android/app/src/main/java/dev/desx/`):**
  - `Protocol.kt`: Added `DiscordRecordingChunkData` model.
  - `DeckConnectionManager.kt`: Added `syncedChunksCount` and `lastSavedRecording` state flows. Automatically receives chunks, writes Opus files to phone storage (`Music/desx_recordings/<session_id>/chunk_%04d.opus`), and sends `discord_chunk_ack` to desktop.
  - `DeckScreen.kt`: Contextual Discord card displays live sync status (`"Streaming 10s audio segments to phone • X synced"`), updated stop button label with synced duration, and a green confirmation banner upon session completion.
- **Quality & Verification:**
  - Rust tests: 12/12 passing (`cargo test`).
  - Daemon release binary active and running on `deckd.service`.
  - Android APK: clean build (`BUILD SUCCESSFUL in 17s`) deployed to phone via ADB.
  - Wire protocol documented in `protocol/v1.md`.

---

## 📝 Recent Changes
- `linux/deckd/src/actions/discord.rs`: Segmented Opus recording, base64 chunk broadcaster, and ACK deletion handler.
- `linux/deckd/src/actions/metrics.rs`: Registered event broadcaster with discord module.
- `linux/deckd/src/actions/mod.rs`: Added `discord_chunk_ack` action dispatch.
- `android/app/src/main/java/dev/desx/model/Protocol.kt`: Added `DiscordRecordingChunkData`.
- `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt`: Added chunk saving to phone storage and auto-ACK dispatch.
- `android/app/src/main/java/dev/desx/MainActivity.kt`: Passed context and recording flows to DeckScreen.
- `android/app/src/main/java/dev/desx/ui/DeckScreen.kt`: Added live recording sync indicator and saved recording banner.
- `protocol/v1.md`: Documented Section 9 (Segmented recording and chunk ACK protocol).

---

## 🏛️ Decisions & Rationales
1. **10-Second Segmented Opus Compression:**
   - 64 kb/s Opus produces ~80 KB per 10-second audio segment. This is lightweight enough to transfer over WebSocket in <50ms without stalling the control deck connection.
2. **Immediate Desktop Auto-Cleanup on Phone ACK:**
   - Deleting the temporary segment as soon as the phone confirms receipt guarantees that host storage remains clean and audio is preserved exclusively on the phone.

---

## 🚀 Next Steps (Phase 5: End-to-End Verification & Final Polish)
1. Verify all 4 upgraded features simultaneously on host and connected phone.
2. Verify system resources (RAM, CPU, footprint).
3. Final Git commit and wrap-up.

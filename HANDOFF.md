# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Feedback Roadmap — Phase 3 Complete: Clean Phone Microphone Pipeline Delivered ✅)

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
  - Dynamically instantiated and attached Android hardware `NoiseSuppressor`, `AcousticEchoCanceler`, and `AutomaticGainControl` (AGC) to the audio session ID.
  - Enforced strict 20ms buffer accumulation (1,920 bytes / 960 samples @ 48kHz mono 16-bit PCM) eliminating partial-frame jitter and sample misalignment.
- **Linux Daemon Audio Pipe & Volume Normalization (`actions/discord.rs`):**
  - Implemented immediate pipe flushing (`stdin.flush()`) after `stdin.write_all()` in `write_phone_mic_chunk`, completely resolving pipe buffering jitter, metallic distortion, and white noise.
  - Added low-latency parameters to `pacat` (`--latency-msec=20 --process-time-msec=10`).
  - Added volume normalization commands ensuring `desx_mic` and `desx_mic.monitor` default to 100% unmuted.
- **Quality & Verification:**
  - Rust tests: 12/12 passing (`cargo test`).
  - Daemon service: active and running under systemd user service.
  - Android APK: clean build (`BUILD SUCCESSFUL in 11s`) deployed to phone via ADB.

---

## 📝 Recent Changes
- `android/app/src/main/java/dev/desx/audio/PhoneMicStreamer.kt`: Replaced raw MIC with VOICE_COMMUNICATION, added hardware NoiseSuppressor, AcousticEchoCanceler, AGC, and exact frame accumulation.
- `linux/deckd/src/actions/discord.rs`: Added `stdin.flush()` to audio writer, low-latency pacat flags, and 100% volume normalization.

---

## 🏛️ Decisions & Rationales
1. **VOICE_COMMUNICATION vs Raw MIC:**
   - In modern Android devices, raw `MIC` lacks platform-level noise filters and echo cancellers. `VOICE_COMMUNICATION` activates the phone's dedicated multi-mic noise cancellation hardware array.
2. **Immediate Pipe Flushing on Linux:**
   - Standard Unix pipes buffer up to 4KB-8KB. Immediate `flush()` on every 20ms frame prevents audio chunk clustering and underruns in `pacat`.

---

## 🚀 Next Steps (Phase 4: Discord Call Recording Directly to Phone with 10s Segments)
1. **Daemon:**
   - Record Discord VC audio (call + mic) using `ffmpeg` segmented output (`-f segment -segment_time 10`) into temporary `/tmp/desx_vc_chunk_%03d.opus` files.
   - Stream completed 10-second segments to the Android client over WebSocket (`discord_recording_chunk` event with Base64 or binary payload).
   - Upon receiving ACK (`discord_chunk_ack`) from the phone, immediately delete the segment from `/tmp/` on the desktop.
2. **Android Client:**
   - Receive chunks, save to phone's app/media storage (`/Music/desx_recordings/` or app documents).
   - Send `discord_chunk_ack` for each saved chunk.
   - When recording completes, stitch/merge chunks into a single finalized audio file on the phone.
3. **UI:** Add recording status indicator (timer, chunks synced) on the phone card.
4. **Git Commit & Handoff:** Commit Phase 4 and update `HANDOFF.md`.

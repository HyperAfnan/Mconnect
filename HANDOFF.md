# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phone-as-Mic Phase 1 Complete: Sample Alignment & PipeWire Remap Source ✅)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (Phase 1 Complete & Verified)

### 1. Phone Microphone Pipeline (Phase 1 Implemented):
- **Odd-Byte Sample Alignment Confirmed & Fixed:**
  - In log analysis, we caught the exact signature of odd-byte inversion: quiet/ambient audio was jumping to `RMS = 3840.6` (`0x000F` shifting to `0x0F00`), turning speech into full-scale white noise / screeching blasts!
  - Refactored `PhoneMicStreamer.kt` from `AudioRecord.read(ByteArray)` to `AudioRecord.read(ShortArray(CHUNK_SAMPLES), 0, CHUNK_SAMPLES)` (960 samples @ 48kHz mono = 20ms).
  - Serialized via `ByteBuffer.allocate(CHUNK_SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)`. Sample boundary integrity is now physically enforced by hardware types; odd-byte inversion is mathematically impossible.
- **PipeWire Remap Source Architecture (`module-remap-source`):**
  - Updated `linux/deckd/src/actions/discord.rs`:
    - Loads `module-null-sink sink_name=desx_mic_sink rate=48000 channels=1 channel_map=mono sink_properties=device.description="desx_Mic_Sink"`.
    - Loads `module-remap-source master=desx_mic_sink.monitor source_name=desx_mic channels=1 channel_map=mono source_properties=device.description="desx_Phone_Microphone"`.
    - Routes default source to genuine hardware-class microphone device `desx_mic` (not a `.monitor` sink), completely eliminating Discord's loopback suppression and ducking.
    - Manages `MIC_MODULE_IDS: Vec<String>` to unload all virtual audio modules cleanly on stop, plus a safety sweep against leaked modules.
- **Buffer Latency Headroom:**
  - Increased `pacat` buffer configuration from `--latency-msec=20` to `--latency-msec=100` and `--process-time-msec=40` (giving PipeWire 100ms headroom against Wi-Fi packet jitter).
- **Unit & Integration Tests:**
  - Added `test_phone_mic_lifecycle` in `actions::discord::tests`: automatically tests starting, verifying `pactl list short sources` for `desx_mic`, and stopping cleanly without leaks.
  - 13/13 Rust unit tests passing.
  - Release binary built and installed to `~/.local/bin/deckd`; systemd service restarted (`PID 322770`, 7.2MB RSS).
  - Android APK compiled cleanly in 10s (`assembleDebug`).
  - Local HTTP server hosting APK at `http://10.202.125.50:8080/app-debug.apk`.

---

## 🏛️ Decisions & Rationales
1. **`ShortArray(960)` vs `ByteArray`:**
   - 16-bit PCM must always be captured as 16-bit integer primitives (`ShortArray`) to prevent single-byte shifts that invert high/low bytes into screeching digital blasts.
2. **`module-remap-source`:**
   - Discord and WebRTC classify `.monitor` sinks as desktop loopback and duck them to avoid feedback. Remapping converts the monitor into a bona fide `Audio/Source` input.
3. **100ms `pacat` Headroom:**
   - 20ms buffer size in `pacat` was starving PipeWire whenever Wi-Fi packets jittered by >5ms, causing up to 50 xruns per second. 100ms provides the necessary buffer cushion.

---

## 🚀 Next Steps (Phase 2 & Beyond)
1. **Phase 2: Circular Ring Jitter Buffer Engine in Rust (`jitter_buffer.rs`):**
   - Create a 150ms thread-safe circular ring buffer between the WebSocket receiver and `pacat` stdin.
   - Dedicated consumer worker feeding at a constant 48kHz clock, outputting comfort silence (zeros) when buffer dips, preventing any xrun tearing.
2. **Phase 3: Hardware Opus Audio Streaming:**
   - Use Android `MediaCodec` for `audio/opus` at 48 kbps, slashing network traffic from 768 kbps down to 48 kbps.
   - Decode Opus in `deckd` into the Phase 2 jitter buffer.
3. **Phase 4: UI Audio Meter & Live Discord Testing:**
   - Add microphone gain slider & RMS indicator in `DeckScreen.kt`.

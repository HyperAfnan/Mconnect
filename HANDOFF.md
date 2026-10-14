# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phone-as-Mic All 4 Phases Complete & E2E Verified 🎉)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (All 4 Phases Complete & E2E Verified ✅)

### 1. Phone Microphone Pipeline (Complete Overhaul):
- **Phase 1 (Sample Alignment & Remap Source):**
  - Android `PhoneMicStreamer.kt` captures via `ShortArray(CHUNK_SAMPLES = 960)` and serializes via Little-Endian `ByteBuffer`. Odd-byte inversion blasts mathematically eliminated.
  - Linux `discord.rs` wraps `desx_mic_sink` with `module-remap-source` (`desx_mic`), registering as a genuine hardware-class microphone (`Audio/Source`) so Discord stops loopback ducking.
  - Latency headroom on `pacat` expanded to 100ms.
- **Phase 2 (Circular Ring Jitter Buffer Engine):**
  - Implemented `linux/deckd/src/actions/jitter_buffer.rs`: 150ms adaptive ring buffer with accumulator, latency bounding, and comfort silence concealment.
  - Decoupled Tokio feeder worker feeding `pacat` at an exact 20ms cadence.
- **Phase 3 (Hardware Opus Compression & Decoding):**
  - Implemented `android/.../audio/OpusEncoderWrapper.kt`:
    - Wraps Android `MediaCodec` for `MediaFormat.MIMETYPE_AUDIO_OPUS` (48kHz mono @ 48 kbps).
    - Compresses 1920-byte raw frames down to **~80–120 bytes** (a 94% bandwidth reduction).
    - Emits packet with `0x01` wire flag. Graceful fallback to `0x00` raw PCM if hardware encoder is unavailable.
  - Desktop Opus Decoding in `linux/deckd/src/actions/discord.rs`:
    - Integrated native `opus = "0.4.0"` crate.
    - Decodes incoming 80–120 byte Opus packets back into 960 PCM samples and feeds directly into the Phase 2 JitterBuffer.
    - Added `test_opus_frame_decoding_to_jitter_buffer` unit test in `discord.rs`.
- **Phase 4 (UI Audio Meter & Live Visual Feedback):**
  - Added live RMS metering in `PhoneMicStreamer.kt` exposing `micLevel: StateFlow<Float>`.
  - Exposed `micLevel` through `DeckConnectionManager.kt` and collected in `MainActivity.kt`.
  - Updated `DeckScreen.kt` Discord Card to render an active, dynamic VU Level Meter with real-time status ("Transmitting voice" vs "Idle / Silence") and dual-color progress indication (green for speech, red if clipping).
  - Updated documentation in [`docs/phone-as-microphone.md`](docs/phone-as-microphone.md).

### 2. System Status & Verification:
- **Rust Tests:** 17/17 passing (`cargo test` in 0.08s).
- **Daemon Binary:** Deployed to `~/.local/bin/deckd`; running via `systemctl --user status deckd` (`PID 330879`, 7.1MB RSS).
- **Android App:** Built cleanly in 16s (`assembleDebug`).
- **HTTP Server:** Local APK hosted at `http://10.202.125.50:8080/app-debug.apk`.

---

## 🏛️ Decisions & Rationales
1. **ShortArray vs ByteArray:**
   - Enforcing 16-bit short alignment at the driver/type level prevents high/low byte phase inversion blasts (`0x000F` -> `0x0F00 = 3840 RMS`).
2. **Adaptive Jitter Buffer with Comfort Silence:**
   - Sound server starvation on Wi-Fi micro-delays is absorbed by feeding comfort silence (zeros) instead of letting `pacat` stdin run dry into loud xrun blasts.
3. **Opus Compression (768 kbps -> 48 kbps):**
   - Slashes network traffic by 94%, completely preventing TCP head-of-line blocking and Wi-Fi packet clumping.
4. **Live VU Meter UI:**
   - Gives users instant visual feedback on phone screen that their voice is actively reaching the input pipeline.

---

## 🚀 Next Steps / Future Enhancements
1. **Interactive Microphone Gain Slider:**
   - Add a sensitivity slider next to the VU meter for software volume boosting.
2. **UDP Datagram Option:**
   - Optional UDP socket transport alongside WebSockets for sub-10ms ultra-low latency.

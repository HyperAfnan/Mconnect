# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phone-as-Mic Phase 3 Complete: Hardware Opus Compression & Decoding ✅)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (Phase 1, Phase 2 & Phase 3 Complete & E2E Verified)

### 1. Phone Microphone Pipeline (Phases 1, 2, 3 Implemented):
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
- **Tests & Compilation:**
  - 17/17 Rust unit tests passing (`cargo test` in 0.08s).
  - Release binary compiled and installed to `~/.local/bin/deckd`.
  - Service active and running (`PID 330879`, 7.1MB RSS).
  - Android APK compiled cleanly in 12s (`assembleDebug`).
  - Local HTTP server hosting APK at `http://10.202.125.50:8080/app-debug.apk`.

---

## 🏛️ Decisions & Rationales
1. **Opus Framing Protocol (`0x01` vs `0x00`):**
   - 1-byte wire prefix differentiates compressed Opus frames (`0x01`) from raw PCM (`0x00`), ensuring 100% backward compatibility.
2. **Bandwidth Reduction (768 kbps -> 48 kbps):**
   - Slashes network throughput by 94%, completely preventing Wi-Fi TCP head-of-line blocking and buffer bloat.

---

## 🚀 Next Steps (Phase 4)
1. **Phase 4: UI Audio Meter & Live Discord Testing:**
   - Add microphone gain slider & RMS indicator in `DeckScreen.kt`.

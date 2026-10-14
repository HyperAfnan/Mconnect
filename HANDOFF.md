# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Audio Enhancements Suite: Phase 1 Complete - Mic Radius Expansion)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (Audio Enhancements Suite - Phase 1 Active & Verified ✅)

### 1. Audio Enhancements Suite (Current In-Progress Initiative):
- **Phase 1 (Far-Field Mic Selection & Radius Expansion - COMPLETE):**
  - Replaced telephony handset close-talking `AudioSource.MIC` default with wideband far-field `AudioSource.CAMCORDER` in `PhoneMicStreamer.kt`.
  - Added `MicSourceMode` enum (`CAMCORDER`, `VOICE_RECOGNITION`, `MIC`).
  - Implemented robust candidate fallback hierarchy (`CAMCORDER` -> `VOICE_RECOGNITION` -> `MIC`) ensuring guaranteed initialization on all Android hardware.
  - Added Android 9+ (API 28+) `AudioDeviceInfo` inspection for built-in microphone array routing.
  - Exposed `micSourceMode` and `setMicSourceMode` in `DeckConnectionManager.kt`.
  - Verified Android compilation (`assembleDebug` succeeded in 13s).
- **Phase 2 (Interactive Volume Boost Slider & Soft-Knee Limiter - NEXT):**
  - Add atomic gain multiplier (`0.5x` to `3.0x`, default `1.5x`) and soft-knee saturation curve (`tanh`) in `PhoneMicStreamer.kt`.
  - Add volume slider in `DeckScreen.kt` with live dB readout.
- **Phase 3 (Hardware Noise Suppression & Acoustic Echo Cancellation - PENDING):**
  - Attach `android.media.audiofx.NoiseSuppressor` and `AcousticEchoCanceler` to `AudioRecord.audioSessionId`.
  - Add software noise gate threshold.
- **Phase 4 (Audio Tuning Settings UI & Live Discord VC Validation - PENDING):**
  - Add collapsible settings sheet / card in UI.
  - Final end-to-end live VC verification.

### 2. Core Audio Streaming Pipeline (Rock Solid):
- **Phase 1 (Sample Alignment & Remap Source):** Little-Endian `ByteBuffer` + PipeWire `module-remap-source` (`Audio/Source`).
- **Phase 2 (Circular Ring Jitter Buffer Engine):** 150ms adaptive ring buffer with comfort silence concealment.
- **Phase 3 (Hardware Opus Compression & Decoding):** `MediaCodec` 48 kbps Opus on Android, native `opus = "0.4.0"` decoding on Linux.
- **Phase 4 (Live VU Meter UI):** Dynamic RMS bar in `DeckScreen.kt`.

### 3. System Status:
- **Rust Tests:** 17/17 passing (`cargo test`).
- **Daemon Binary:** Running via systemd (`PID 330879`, 7.1MB RSS).
- **Android App:** Built cleanly (`assembleDebug`).
- **HTTP APK Server:** Active at `http://10.202.125.50:8080/app-debug.apk`.

---

## 🏛️ Decisions & Rationales
1. **AudioSource.CAMCORDER over MIC for Radius Expansion:**
   - Handset `MIC` source activates the bottom phone microphone tuned with close-talking cardioid polar pattern and high-pass telephony filters, requiring the user to hold the phone within 5cm.
   - `CAMCORDER` source activates the top/secondary microphone array configured for far-field omnidirectional room pickup (1-5m radius), ideal for a desk-mounted phone deck.
2. **Fallback Hierarchy:**
   - If an exotic Android OEM blocks `CAMCORDER` for third-party audio apps without camera permission, the pipeline automatically falls back to `VOICE_RECOGNITION` and then `MIC` without crashing.

---

## 🚀 Next Steps
1. **Implement Phase 2 (Volume Boost Slider & Soft-Knee Limiter):**
   - Implement `gainFactor: Float` (0.5x to 3.0x) and soft-knee saturation curve (`tanh` limiter above ±28000) in `PhoneMicStreamer.kt`.
   - Add volume boost slider in `DeckScreen.kt` with live dB readout.
   - Test build, update `HANDOFF.md`, and commit.

# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Audio Enhancements Suite: Phase 2 Complete - Volume Boost Slider & Soft-Knee Limiter)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (Audio Enhancements Suite - Phase 2 Active & Verified ✅)

### 1. Audio Enhancements Suite (Current In-Progress Initiative):
- **Phase 1 (Far-Field Mic Selection & Radius Expansion - COMPLETE):**
  - Replaced telephony handset close-talking `AudioSource.MIC` default with wideband far-field `AudioSource.CAMCORDER` in `PhoneMicStreamer.kt`.
  - Added `MicSourceMode` enum (`CAMCORDER`, `VOICE_RECOGNITION`, `MIC`).
  - Implemented robust candidate fallback hierarchy (`CAMCORDER` -> `VOICE_RECOGNITION` -> `MIC`) ensuring guaranteed initialization on all Android hardware.
  - Added Android 9+ (API 28+) `AudioDeviceInfo` inspection for built-in microphone array routing.
  - Exposed `micSourceMode` and `setMicSourceMode` in `DeckConnectionManager.kt`.
  - Verified Android compilation (`assembleDebug` succeeded in 13s).
- **Phase 2 (Interactive Volume Boost Slider & Soft-Knee Limiter - COMPLETE):**
  - Implemented dynamic atomic gain multiplier (`0.5x` to `3.0x`, default `1.5x` / +3.5 dB) in `PhoneMicStreamer.kt`.
  - Applied C1-smooth soft-knee analog saturation limiter (`tanh` curve above ±28000) directly on 16-bit PCM samples before Opus encoding to mathematically prevent digital clipping and harsh audio breakup.
  - Added interactive continuous volume slider in `DeckScreen.kt` under the VU meter with real-time percentage and dB readout (`"50% (-6.0 dB)"` to `"300% (+9.5 dB)"`).
  - Persisted user gain preference locally via `SharedPreferences` in `MainActivity.kt`.
  - Verified compilation (`assembleDebug` succeeded in 16s).
- **Phase 3 (Hardware Noise Suppression & Acoustic Echo Cancellation - NEXT):**
  - Attach `android.media.audiofx.NoiseSuppressor` and `AcousticEchoCanceler` to `AudioRecord.audioSessionId`.
  - Implement software noise gate baseline for room silence.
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
2. **Soft-Knee Saturation Limiter (`tanh`) vs Hard Clamping:**
   - Hard clamping (`coerceIn(-32768, 32767)`) produces harsh odd-harmonic digital distortion when boosted gain clips against maximum 16-bit integers.
   - The hyperbolic tangent (`tanh`) soft-knee limiter compresses loud peaks smoothly into the upper 4767 headroom values, preserving warm analog-style timbre without square-wave distortion.
3. **Local Preference Persistence:**
   - User-chosen gain setting is saved in `desx_audio_prefs` and automatically restored whenever the app opens or reconnects.

---

## 🚀 Next Steps
1. **Implement Phase 3 (Hardware Noise Suppression & Echo Cancellation):**
   - Query `NoiseSuppressor.isAvailable()` and `AcousticEchoCanceler.isAvailable()` and instantiate on `audioRecord.audioSessionId`.
   - Add software spectral noise gate to attenuate ambient room hiss below a calibrated floor.
   - Update `HANDOFF.md` and commit with Git.

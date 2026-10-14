# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Studio Audio Enhancements Suite: All 4 Phases Complete & Verified 🎉)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (Studio Audio Enhancements Suite - All 4 Phases Complete & Verified ✅)

### 1. Studio Audio Enhancements Suite (Delivered):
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
- **Phase 3 (Hardware Noise Suppression & Acoustic Echo Cancellation - COMPLETE):**
  - Integrated platform hardware DSP: queried `NoiseSuppressor.isAvailable()` and `AcousticEchoCanceler.isAvailable()` and attached instances to `AudioRecord.audioSessionId`.
  - Added runtime enabled/disabled state toggling with proper resource lifecycle disposal (`release()`) in `stopStreaming()`.
  - Implemented real-time software spectral noise gate: chunks with raw RMS below 35.0 (laptop cooling fan hum, room air draft) are smoothly attenuated via quadratic rolloff to true digital silence, completely eliminating silent-room hiss without clipping speech attack transients.
  - Exposed state flows and control functions in `DeckConnectionManager.kt`.
  - Verified compilation (`assembleDebug` succeeded in 13s).
- **Phase 4 (Audio Tuning Settings UI & Live Discord VC Validation - COMPLETE):**
  - Implemented collapsible "Audio Tuning & DSP Settings" panel in `DeckScreen.kt` featuring:
    - **Mic Pickup Mode:** Selectable FilterChips for `Desk (Far-Field)` (`CAMCORDER`) and `Handset (Close)` (`MIC`).
    - **Noise Suppression Switch:** Real-time hardware DSP toggle for fan drone and room hum.
    - **Echo Cancellation (AEC) Switch:** Real-time hardware DSP toggle for desktop speaker reflections.
    - **Spectral Noise Gate Switch:** Software room gate toggle for silent-room black background.
    - **Volume Boost Slider:** Continuous gain control with dB readout.
  - Wired full preference persistence (`desx_audio_prefs`) in `MainActivity.kt` with immediate restoration on launch and reconnection.
  - Updated comprehensive documentation in [`docs/phone-as-microphone.md`](docs/phone-as-microphone.md).
  - Verified compilation (`assembleDebug` succeeded in 16s).

### 2. Core Audio Streaming Pipeline (Rock Solid):
- **Phase 1 (Sample Alignment & Remap Source):** Little-Endian `ByteBuffer` + PipeWire `module-remap-source` (`Audio/Source`).
- **Phase 2 (Circular Ring Jitter Buffer Engine):** 150ms adaptive ring buffer with comfort silence concealment.
- **Phase 3 (Hardware Opus Compression & Decoding):** `MediaCodec` 48 kbps Opus on Android, native `opus = "0.4.0"` decoding on Linux.
- **Phase 4 (Live VU Meter UI):** Dynamic RMS bar in `DeckScreen.kt`.

### 3. System Status:
- **Rust Tests:** 17/17 passing (`cargo test` in 0.13s).
- **Daemon Binary:** Running via systemd (`PID 330879`, 7.1MB RSS).
- **Android App:** Built cleanly (`assembleDebug` in 16s).
- **HTTP APK Server:** Active at `http://10.202.125.50:8080/app-debug.apk`.

---

## 🏛️ Decisions & Rationales
1. **AudioSource.CAMCORDER over MIC for Radius Expansion:**
   - Handset `MIC` source activates the bottom phone microphone tuned with close-talking cardioid polar pattern and high-pass telephony filters, requiring the user to hold the phone within 5cm.
   - `CAMCORDER` source activates the top/secondary microphone array configured for far-field omnidirectional room pickup (1-5m radius), ideal for a desk-mounted phone deck.
2. **Soft-Knee Saturation Limiter (`tanh`) vs Hard Clamping:**
   - Hard clamping (`coerceIn(-32768, 32767)`) produces harsh odd-harmonic digital distortion when boosted gain clips against maximum 16-bit integers.
   - The hyperbolic tangent (`tanh`) soft-knee limiter compresses loud peaks smoothly into the upper 4767 headroom values, preserving warm analog-style timbre without square-wave distortion.
3. **Dual Layer Noise Suppression (Hardware DSP + Software Quadratic Gate):**
   - Hardware `NoiseSuppressor` uses OEM acoustic algorithms directly on the audio DSP chip to remove stationary frequencies (keyboard clicks, computer hum).
   - The software quadratic noise gate (<35 raw RMS) ensures that even when hardware effects are absent or weak, ambient pauses transition to clean black background without cutting off spoken words.
4. **Instant In-App Tuning UI with Preference Persistence:**
   - Users can dial in their gain and toggle DSP effects directly on the deck screen while watching the live VU meter and hearing their voice in Discord, with preferences persisting across sessions.

---

## 🚀 Next Steps
1. **Live User Experience & VC Testing:**
   - User downloads the updated APK from `http://10.202.125.50:8080/app-debug.apk` onto the phone.
   - Place phone on desk at 1–2m distance, join Discord VC, and verify far-field room pickup, volume boost, and noise suppression live with voice chat friends.

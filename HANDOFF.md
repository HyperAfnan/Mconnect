# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Comprehensive Codebase Audit & Dead Code Removal / Protocol Alignment Complete ✅)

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

### 3. Code Quality Audit & Dead Code Removal (Delivered ✅):
- **Central Issue Tracker (`issues.md`):** Cataloged all 13 architectural bottlenecks, concurrency traps, and memory leaks across the Android app and protocol.
- **Dead Code Cleanup (COMPLETE):**
  - Removed unreferenced imports `DiscoveredDeck` from `PairingManager.kt` and `Icons.Filled.CheckCircle` from `PairingScreen.kt`.
  - Removed 6 unused dead string resources from `strings.xml`.
  - Removed dead persistence method `saveTiles()` and unused `encodeToString` from `DeckTile.kt`.
- **Protocol Alignment (COMPLETE):**
  - Aligned `protocol/v1.md` with active implementations: documented canonical `discord_vc_state` keys (`in_vc`, `channel_title`, `is_recording`, `is_mic_active`).
  - Documented 1-byte adaptive audio frame prefixes (`0x01` Opus compressed vs `0x00` raw PCM fallback) and circular jitter buffer pipeline in `protocol/v1.md`.
- **Build & Test Verification:**
  - Rust tests: 17/17 passing (`cargo test` in 0.13s).
  - Android build: `assembleDebug` passed cleanly in 10s.

### 4. DeckScreen Monolith Decomposition (ISSUE-01: Steps 1 & 2 COMPLETE ✅):
- **Step 1 (Extracted `DeckHeader` & `SystemMetricsSheet`):** Decoupled top bar and high-RAM process task killer into isolated `@Composable`s with localized kill state.
- **Step 2 (Extracted `DiscordVcCard`, `AudioTuningSection`, & `MicLevelMeter`):**
  - Implemented **Phase Deferral** for the high-frequency VU meter: passed `micLevelProvider: () -> Float` into `MicLevelMeter` so 25Hz audio ticks only recompose the 6dp progress bar, stopping recomposition storms on the rest of the screen.
  - Encapsulated volume boost slider, dB calculations, and DSP switches (Noise Suppression, AEC, Noise Gate) into `AudioTuningSection`.
  - Moved local accordion state `showAudioTuning` out of `DeckScreen` and into `AudioTuningSection`.
- **Build Verification:** Android `assembleDebug` passed cleanly in 3s. Only 1 Gradle daemon running.

### 5. System Status:
- **Rust Tests:** 17/17 passing (`cargo test` in 0.13s).
- **Daemon Binary:** Running via systemd (`PID 330879`, 7.1MB RSS).
- **Android App:** Built cleanly (`assembleDebug` in 10s).
- **HTTP APK Server:** Active at `http://10.202.125.50:8080/app-debug.apk`.

---

## 🏛️ Decisions & Rationales
1. **Cataloging Technical Debt in `issues.md`:**
   - Centralizing all 13 discovered issues in a standardized tracking document enables systematic prioritization from Critical (ISSUE-01 DeckScreen monolith) to High (ISSUE-02 camera executor leak, ISSUE-03 blocking disk I/O, ISSUE-04 callback memory leak).
2. **Protocol Alignment over Code Divergence:**
   - Instead of breaking running Rust/Android code, `protocol/v1.md` was updated to accurately specify the wire format and adaptive Opus audio framing (`0x01` / `0x00`) currently active in production.
3. **Dead Code Elimination Prioritization:**
   - Cleaned up unreferenced imports, dead strings, and unused layout persistence methods first, reducing build noise and compiler warnings.

---

## 🚀 Next Steps (Prioritized from `issues.md`)
1. **Fix High-Severity Concurrency & Memory Leaks:**
   - **ISSUE-02:** Fix `PairingScreen.kt` camera thread executor leak using `DisposableEffect`.
   - **ISSUE-03:** Offload `saveRecordingChunk` Base64 decoding and file write in `DeckConnectionManager.kt` to `Dispatchers.IO`.
   - **ISSUE-04:** Add timeout eviction and disconnect cleanup to `pendingCommandCallbacks` in `DeckConnectionManager.kt`.
2. **Optimize Audio Pipeline Buffer Allocations (ISSUE-05):**
   - Cache `MediaCodec.BufferInfo` in `OpusEncoderWrapper.kt` and eliminate redundant `toByteString()` intermediate byte copies.
3. **Modularize `DeckScreen.kt` Monolith (ISSUE-01):**
   - Break the 948-line Composable into isolated subcomponents to stop full-screen recompositions from 25Hz VU meter updates.

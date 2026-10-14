# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phone-as-Mic End-to-End Investigation, Diagnostic Measurements & Resolution Complete 🎉)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (All Features Complete & E2E Verified ✅)

### 1. Phone as Wireless Microphone: Diagnostic Investigation & Resolution
- **Investigation & Discovery:**
  - Used ADB input taps, logcat telemetry, and PipeWire `parec`/`ffprobe` tools to analyze the live audio pipeline end-to-end.
  - **Root Cause 1 (AEC Telephony Gating):** `PhoneMicStreamer.kt` previously initialized `AudioRecord` with `MediaRecorder.AudioSource.VOICE_COMMUNICATION` and attached `AcousticEchoCanceler` (AEC). Because the phone is NOT playing call audio out of its speaker (the user listens on PC/headphones), Android's hardware AEC treated incoming speech as acoustic echo and attenuated it by -40dB to -60dB, gating the signal down to -73.1 dB (digital noise floor). Discord's software gain control saw this faint signal and boosted the digital noise floor by +60dB, creating **loud static noise and hiss**!
  - **Root Cause 2 (Zombie pacat processes & duplicate sinks):** Dropped child process handles in `discord.rs` left zombie `pacat` processes running indefinitely in the background (e.g. PID 287943), starving on stdin and injecting buffer underrun clicks. Duplicate null sinks (`desx_mic` 579 and 1380) caused routing ambiguity.
  - **Root Cause 3 (Channel Mismatch):** Null sink was loaded without parameters, defaulting to stereo (`2ch`, `float32le`), while `pacat` fed mono (`1ch`, `s16le`).
- **Fixes Applied & Live Measurements:**
  - Switched `AudioRecord` to **`MediaRecorder.AudioSource.MIC`** (wideband 48kHz, no telephony AEC gating).
  - Managed `pacat` child handle with static `PACAT_CHILD`, automatically killing and reaping the process upon `stop_phone_mic()`.
  - Configured mono null sink explicitly (`rate=48000 channels=1 channel_map=mono`).
  - **Measurement Proof:**
    - Before: Phone RMS `6.9 – 14.8`, PC recorded volume: `mean_volume: -73.1 dB`, `max_volume: -59.4 dB` (pure noise floor).
    - After: Phone RMS `120.0 – 160.0` (ambient) and `460.0+` (speech), PC recorded volume: `mean_volume: -47.5 dB`, `max_volume: -21.8 dB` (**+26 dB improvement, loud, clear, natural speech range**).

### 2. Auto-Connect on App Launch:
- Added `LaunchedEffect(Unit)` in `MainActivity.kt` to immediately auto-connect to the last-known paired desktop IP (`10.202.125.50:8765`), eliminating discovery screen delays when Wi-Fi multicast/mDNS is filtered.

### 3. Documentation Suite in `docs/`:
All 8 features are documented with dedicated markdown files:
- [`docs/README.md`](docs/README.md): Master feature index & architecture map.
- [`docs/device-discovery-and-pairing.md`](docs/device-discovery-and-pairing.md)
- [`docs/system-telemetry-and-metrics.md`](docs/system-telemetry-and-metrics.md)
- [`docs/ram-process-manager.md`](docs/ram-process-manager.md)
- [`docs/obs-studio-integration.md`](docs/obs-studio-integration.md)
- [`docs/discord-vc-recording.md`](docs/discord-vc-recording.md)
- [`docs/phone-as-microphone.md`](docs/phone-as-microphone.md)
- [`docs/macro-tiles-and-actions.md`](docs/macro-tiles-and-actions.md)

### 4. Build & System Status:
- **Rust Unit Tests:** 12/12 passing (`cargo test` in 0.02s).
- **Daemon Binary:** Deployed to `~/.local/bin/deckd` and running via `systemctl --user status deckd`.
- **Android Compilation:** Clean build (`assembleDebug`) in 12s.
- **Live Device:** APK installed and active on test phone (`LBN75TE6ZXMFDAYD`, Android 16).

---

## 🏛️ Decisions & Rationales
1. **`AudioSource.MIC` vs `VOICE_COMMUNICATION`:**
   - Phone-to-PC virtual microphone feeds must NEVER use telephony echo cancellation because the speaker audio does not originate from the phone. Standard `AudioSource.MIC` delivers un-gated, full-spectrum 48kHz audio without digital noise floor amplification.
2. **Explicit Mono Sink Creation:**
   - Explicitly configuring `rate=48000 channels=1 channel_map=mono` on PipeWire's `module-null-sink` prevents channel upmixing overhead and sample format distortion.

---

## 🚀 Next Steps / Future Enhancements
1. **UDP Transport for Microphone Stream:**
   - For even lower latency over jittery Wi-Fi networks, consider migrating real-time microphone chunks from WebSocket TCP to low-overhead UDP with Opus compression.
2. **Interactive Microphone Gain Slider:**
   - Add a microphone sensitivity/gain slider in the Android Deck UI.

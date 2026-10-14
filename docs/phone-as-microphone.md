# Phone as Wireless Microphone

## 📌 Overview
The **Phone as Wireless Microphone** feature allows the user to use their Android phone's built-in microphone as a virtual audio input device on their Arch Linux laptop. When enabled, a virtual microphone node (`desx_mic.monitor`) appears in PulseAudio and PipeWire, selectable in Discord, OBS Studio, Audacity, or any voice chat application.

---

## 🏗️ Architecture & Signal Chain

```mermaid
flowchart LR
    A["Phone Microphone"] --> B["Android AudioRecord (48kHz, 16-bit Mono PCM via AudioSource.MIC)"]
    B --> C["Hardware AutomaticGainControl (AGC)"]
    C --> D["Strict 20ms Frame Buffer (1920 bytes)"]
    D -->|Binary WebSocket Frames| E["deckd Rust Daemon"]
    E -->|write_all & flush()| F["pacat Subprocess (channels=1, rate=48000)"]
    F --> G["desx_mic Virtual Mono Null-Sink"]
    G --> H["desx_mic.monitor Source"]
    H --> I["Discord / Apps Recording Input"]
```

---

## 🔍 Deep-Dive Investigation & Root Causes Discovered

During live ADB and PipeWire telemetry inspection on the real connected device (`realme RMX3868`), we uncovered and resolved three critical root causes:

### 1. The "Only Static Noise, No Voice" Mystery: Hardware Echo Canceler Gating
- **What happened previously:** The app initialized `AudioRecord` with `MediaRecorder.AudioSource.VOICE_COMMUNICATION` and attached Android's hardware `AcousticEchoCanceler` (AEC).
- **The Catch:** AEC algorithms expect a speakerphone reference signal from the phone's speaker to subtract echo. Because the phone was NOT playing the call audio (the user listens on PC/headphones), the phone's hardware AEC treated all incoming voice as "acoustic echo" and **attenuated it by -40dB to -60dB**!
- **Discord Amplification:** The phone's hardware noise suppressor then gated the signal down to **-73.1 dB** (digital silence/noise floor). When Discord's software gain control saw this faint signal, it boosted the digital noise floor by **+60 dB**, blasting **loud static hiss** into the voice call.
- **The Fix:** Switched to **`MediaRecorder.AudioSource.MIC`** without telephony AEC. Wideband 48kHz frequency response was restored.
- **The Verification Measurement:**
  - `VOICE_COMMUNICATION` with AEC: Phone RMS `6.9 – 14.8`, PC recorded volume: `mean_volume: -73.1 dB`.
  - `AudioSource.MIC`: Phone RMS `120.0 – 160.0` (ambient) and `460.0+` (speech), PC recorded volume: `mean_volume: -47.5 dB`, `max_volume: -21.8 dB` (**+26 dB improvement directly into the natural human speech dynamic range**).

### 2. Zombie `pacat` Processes & Duplicate Virtual Sinks
- **What happened previously:** In `linux/deckd/src/actions/discord.rs`, the spawned `pacat` process child handle was dropped without storing it or calling `.kill()`. Because `std::process::Command` was used, dropping the child handle left `pacat` running as a permanent background zombie (PID 287943).
- Every time Phone Mic was turned on, a new sink was created (`desx_mic` 579 and 1380), leaving an orphaned `pacat` process starving on stdin and injecting buffer underrun clicks into PipeWire.
- **The Fix:** Stored the child in a static `PACAT_CHILD` lock, killing and reaping `pacat` upon `stop_phone_mic()`, and unloading any existing `desx_mic` module before creating a new one.

### 3. Channel Mapping Mismatch (Mono vs Stereo)
- **What happened previously:** `module-null-sink` was created without parameters, defaulting to a stereo (`2ch`, `float32le`) sink, while `pacat` was streaming mono (`--channels=1`, `s16le`).
- **The Fix:** Explicitly load the sink as:
  `pactl load-module module-null-sink sink_name=desx_mic rate=48000 channels=1 channel_map=mono`.

---

## 🛠️ Implementation Details

### Linux Daemon (`linux/deckd/src/actions/discord.rs`)
1. **Virtual Device Creation (`start_phone_mic()`):**
   - Automatically unloads any stale `desx_mic` modules and kills zombie `pacat` processes.
   - Loads a clean mono null-sink (`channels=1 channel_map=mono rate=48000`).
   - Unmutes and normalizes volume of `desx_mic` and `desx_mic.monitor` to 100%.
   - Spawns `pacat` with low-latency flags (`--latency-msec=20 --process-time-msec=10`).
   - Stores `Child` in `PACAT_CHILD` for clean lifecycle management.
2. **Audio Feeder (`write_phone_mic_chunk()`):**
   - Logs incoming audio chunk RMS every 1 second (50 chunks) to verify real-time volume.
   - Writes 16-bit PCM frames into `pacat` stdin followed by `stdin.flush()`.

### Android Client (`android/app/src/main/java/dev/desx/audio/PhoneMicStreamer.kt`)
1. **Audio Capture:**
   - Sample rate: 48,000 Hz, Mono, 16-bit Signed PCM (`AudioFormat.ENCODING_PCM_16BIT`).
   - Source: `MediaRecorder.AudioSource.MIC` (clean, un-gated, full-frequency capture).
2. **Platform DSP Effects:**
   - Hardware `AutomaticGainControl` (AGC) for natural speech level leveling.
   - Bypasses phone-call `AcousticEchoCanceler` and telephony `MODE_IN_COMMUNICATION`.
3. **Real-Time Streamer:**
   - Strict 20ms chunking (960 samples = 1,920 bytes per frame).
   - Real-time RMS volume computation and debug logging.

---

## ✅ Current Status
- **Status:** Complete & E2E Verified on Live Device.
- Live tests show clean 50 chunks/sec streaming with real room speech recorded at -21.8 dB peak on `desx_mic.monitor`.
- `pacat` and `module-null-sink` clean up with zero zombie processes or duplicate sinks.

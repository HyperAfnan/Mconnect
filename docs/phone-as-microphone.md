# Phone as Wireless Microphone

## 📌 Overview
The **Phone as Wireless Microphone** feature turns the Android phone into a studio-grade, low-latency wireless microphone for an Arch Linux desktop. It appears as a genuine hardware-class audio input device (`desx_mic` via PipeWire `module-remap-source`), seamlessly selectable in Discord, OBS Studio, Audacity, or any voice chat application.

---

## 🏗️ Architecture & Signal Chain

```mermaid
flowchart TD
    subgraph Android [Phone Mic Pipeline]
        A["Phone Microphone"] --> B["AudioRecord (48kHz Mono, AudioSource.MIC)"]
        B --> C["ShortArray(960) Hardware Sample Alignment"]
        C --> D{"OpusEncoderWrapper (MediaCodec)"}
        D -- "Supported" --> E["Opus Frame (~100 bytes, Wire Prefix 0x01)"]
        D -- "Fallback" --> F["Little-Endian PCM (1920 bytes, Wire Prefix 0x00)"]
        E --> G["WebSocket Binary Frame"]
        F --> G
    end

    subgraph Linux [deckd Rust Daemon]
        G --> H["server.rs: Binary Message Handler"]
        H --> I{"Frame Type Header"}
        I -- "0x01 (Opus)" --> J["opus::Decoder (48kHz Mono) -> 960 PCM Samples"]
        I -- "0x00 / Raw" --> K["Raw PCM Slices"]
        J --> L["JitterBuffer (150ms Adaptive Ring Buffer)"]
        K --> L
        L -->|Constant 20ms Cadence + Silence Concealment| M["pacat Feeder (--latency-msec=100)"]
    end

    subgraph PipeWire [System Audio Graph]
        M --> N["desx_mic_sink: module-null-sink"]
        N --> O["desx_mic: module-remap-source (media.class = Audio/Source)"]
        O --> P["Discord / OBS / System Applications"]
    end
```

---

## 🔬 Root Causes Diagnosed & Resolved

### 1. 16-bit PCM Odd-Byte Misalignment ("Blast / Screeching Audio")
- **Cause:** When raw audio is read directly into a `ByteArray`, any off-by-one byte boundary shift causes high and low bytes of 16-bit signed PCM samples to swap (`0x000F` turns into `0x0F00 = 3840.0 RMS`). This converts soft speech or room background noise into **instant, full-scale digital white noise / screeching blasts**.
- **Fix:** Switched capture to `ShortArray(CHUNK_SAMPLES = 960)` and serialized via Little-Endian `ByteBuffer`. The type system and hardware driver guarantee 100% sample boundary integrity.

### 2. Wi-Fi Packet Jitter & PipeWire Starvation ("Tearing Static / Xrun Noise")
- **Cause:** Streaming raw PCM (768 kbps) over Wi-Fi TCP caused packets to burst. Direct writes to `pacat` with `--latency-msec=20` starved the sound server during minor Wi-Fi jitter delays, triggering 30–50 xruns per second.
- **Fix:** Implemented `actions/jitter_buffer.rs`:
  - 150ms adaptive circular ring buffer with network slice accumulator.
  - 60ms pre-buffering gate to absorb initial Wi-Fi connection jitter.
  - **Packet Loss Concealment (PLC):** If Wi-Fi packets arrive late, outputs comfort silence (`[0u8; 1920]`) instead of letting PipeWire starve into an underrun blast.
  - Dedicated Tokio worker drains at a strict 20ms clock cadence into `pacat`.

### 3. Loopback Ducking on `.monitor` Sinks
- **Cause:** Previously exposed `desx_mic.monitor`. PipeWire treats monitor nodes as speaker loopbacks, triggering Discord's aggressive loopback suppression and ducking.
- **Fix:** Wrapped the null sink with `module-remap-source`, classifying `desx_mic` as a genuine hardware-class microphone input (`Audio/Source`).

### 4. Bandwidth Saturation (768 kbps -> 48 kbps)
- **Cause:** Uncompressed 48kHz audio consumed 96 kB/sec over TCP, causing Wi-Fi buffer bloat.
- **Fix:** Hardware Opus compression via Android `MediaCodec` and native desktop decoding via the Rust `opus` crate. Bandwidth reduced by **94%** down to ~48 kbps (~100 bytes per 20ms frame).

---

## 🛠️ Implementation Details

### Linux Daemon (`linux/deckd/src/actions/`)
1. **`jitter_buffer.rs`:** Thread-safe circular ring buffer with slice accumulator, latency bounding, and zero-amplitude comfort silence.
2. **`discord.rs`:**
   - `start_phone_mic()`: Loads `desx_mic_sink` and `desx_mic` via `module-remap-source`, sets default source, and launches `pacat` with 100ms headroom.
   - `write_phone_mic_chunk()`: Decodes Opus frames (`0x01` prefix) or parses raw PCM (`0x00`), pushing PCM frames into `JitterBuffer`.
   - Dedicated 20ms feeder worker feeding `pacat` stdin.
   - `stop_phone_mic()`: Cleans up child process, aborts feeder task, and unloads all modules.

### Android Client (`android/app/src/main/java/dev/desx/`)
1. **`audio/OpusEncoderWrapper.kt`:** Hardware `MediaCodec` encoder for `audio/opus` at 48kHz mono, 48 kbps.
2. **`audio/PhoneMicStreamer.kt`:** `ShortArray(960)` capture loop with real-time RMS metering and adaptive Opus/PCM framing.
3. **`ui/DeckScreen.kt`:** Live animated VU Meter bar displaying microphone input level and transmission status in real time.

---

## ✅ Verification & Status
- **Status:** Complete, All 4 Phases Implemented & E2E Tested.
- **Tests:** 17/17 Rust unit tests passing (`cargo test` including jitter buffer and Opus decode pipeline).
- **Daemon Binary:** Deployed to `~/.local/bin/deckd` (`deckd.service` active with 7.1MB RSS).
- **Android App:** Built cleanly with Opus encoder wrapper and live VU meter.

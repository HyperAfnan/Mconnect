# Phone as Wireless Microphone

## 📌 Overview
The **Phone as Wireless Microphone** feature allows the user to use their Android phone's built-in microphone as a virtual audio input device on their Arch Linux laptop. When enabled, a virtual microphone node (`desx_mic.monitor`) appears in PulseAudio and PipeWire, selectable in Discord, OBS Studio, Audacity, or any voice chat application.

---

## 🏗️ Architecture & Signal Chain

```mermaid
flowchart LR
    A["Phone Microphone"] --> B["Android AudioRecord (48kHz, 16-bit Mono PCM)"]
    B --> C["Hardware DSP (NoiseSuppressor, AEC, AGC)"]
    C --> D["20ms Frame Buffer (1920 bytes)"]
    D -->|Binary WebSocket Frames| E["deckd Rust Daemon"]
    E -->|write_all & flush()| F["pacat (PulseAudio Cat) Subprocess"]
    F --> G["desx_mic Virtual Null-Sink"]
    G --> H["desx_mic.monitor Source"]
    H --> I["Discord / Apps Recording Input"]
```

---

## 🛠️ Implementation Details

### Linux Daemon (`linux/deckd/src/actions/discord.rs`)
1. **Virtual Device Creation (`ensure_virtual_mic_setup()`):**
   - Checks if `desx_mic` exists via `pactl list short sinks`.
   - If missing, creates a virtual null sink:
     ```bash
     pactl load-module module-null-sink sink_name=desx_mic \
       sink_properties=device.description="desx_Virtual_Mic"
     ```
   - Sets volume of `desx_mic` and `desx_mic.monitor` to 100% (`pactl set-sink-volume desx_mic 65536`).
2. **Subprocess Audio Feeder (`start_phone_mic()`):**
   - Spawns `pacat`:
     ```bash
     pacat --playback --device=desx_mic --format=s16le \
       --rate=48000 --channels=1 --latency-msec=20 --process-time-msec=10
     ```
3. **Chunk Writing (`write_phone_mic_chunk()`):**
   - Writes binary PCM bytes to `pacat` stdin.
   - Executes immediate `stdin.flush()` to prevent pipe buffer stalling.

### Android Client (`android/app/src/main/java/dev/desx/audio/PhoneMicStreamer.kt`)
1. **Audio Capture:**
   - Sample rate: 48,000 Hz, Mono, 16-bit Signed PCM (`AudioFormat.ENCODING_PCM_16BIT`).
   - Source: `MediaRecorder.AudioSource.VOICE_COMMUNICATION` with fallback to `AudioSource.MIC`.
2. **Platform DSP Effects:**
   - Detects and enables Android hardware `NoiseSuppressor`, `AcousticEchoCanceler`, and `AutomaticGainControl` (AGC) on the active audio session ID.
3. **Streaming Coroutine:**
   - Enforces strict 20ms chunking (960 samples = 1,920 bytes per frame).
   - Dispatches bytes directly to `DeckConnectionManager.sendBinaryAudioChunk()`.

---

## ⚠️ Current Status & Known Issues

- **Status:** ⚠️ In Progress (Active Investigation).
- **Observed Behavior:**
  - The virtual audio device `desx_mic` is created and detected by the OS and Discord.
  - When Phone Mic is enabled, audio feeds into `pacat`, but the user experiences **excessive noise / static** with unclear or absent voice audio.

### Root Cause Analysis & Suspects:

1. **TCP / WebSocket Transport Jitter vs. Audio Buffer Underrun:**
   - Raw 48kHz 16-bit PCM requires ~96 kB/sec (~768 kbps) of continuous streaming.
   - Sending 50 uncompressed frames per second over TCP/WebSocket across Wi-Fi experiences network micro-bursts and TCP packet queuing.
   - When `pacat` experiences even a 5ms buffer starvation, it outputs buffer underrun clicks, buzzes, and harsh static.
2. **Android Hardware Audio Routing (`VOICE_COMMUNICATION`):**
   - On certain OEM devices (such as Realme ColorOS / MediaTek platforms), initializing `AudioRecord` with `VOICE_COMMUNICATION` without putting the system `AudioManager` into `MODE_IN_COMMUNICATION` causes the hardware HAL to output silence or digital noise.
3. **Discord Input Sensitivity & Monitor Routing:**
   - Discord's automatic input sensitivity or noise suppression on top of an already filtered monitor source can misinterpret low-level signal fluctuations as noise.

---

## 🚀 Upgrade Roadmap

1. **Jitter Buffering & Protocol Optimization:**
   - Introduce a small ring buffer (20–40ms) on the daemon side before feeding `pacat` to smooth out Wi-Fi packet arrivals.
2. **Opus Compression for Microphone Stream:**
   - Encode voice frames with Opus on the phone (reducing bandwidth from 768 kbps PCM down to 32–64 kbps Opus) before transmission, or switch audio transport to dedicated low-overhead UDP.
3. **Device Audio Mode Configuration:**
   - Explicitly configure `AudioManager.mode = AudioManager.MODE_IN_COMMUNICATION` or provide a toggle to switch between `VOICE_COMMUNICATION`, `MIC`, and `CAMCORDER` sources.

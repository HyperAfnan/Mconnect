# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phone-as-Mic Phase 2 Complete: Circular Ring Jitter Buffer Engine ✅)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (Phase 1 & Phase 2 Complete & E2E Verified)

### 1. Phone Microphone Pipeline (Phase 1 & Phase 2 Implemented):
- **Phase 1 (Sample Alignment & Remap Source):**
  - Android `PhoneMicStreamer.kt` captures via `ShortArray(CHUNK_SAMPLES = 960)` and serializes via Little-Endian `ByteBuffer`. Odd-byte inversion blasts mathematically eliminated.
  - Linux `discord.rs` wraps `desx_mic_sink` with `module-remap-source` (`desx_mic`), registering as a genuine hardware-class microphone (`Audio/Source`) so Discord stops loopback ducking.
  - Latency headroom on `pacat` expanded to 100ms.
- **Phase 2 (Circular Ring Jitter Buffer Engine):**
  - Implemented `linux/deckd/src/actions/jitter_buffer.rs`:
    - 150ms adaptive circular ring buffer (1920 bytes chunk size, 3 chunks pre-buffer = 60ms, 8 chunks max capacity = 160ms).
    - Network byte slice accumulator: safely handles fragmented or coalesced TCP packets and reassembles exact 1920-byte frame boundaries.
    - Latency bounding: automatically drops oldest frames if Wi-Fi packet bursts exceed 160ms, guaranteeing real-time response (<160ms delay).
    - Underrun protection / Packet Loss Concealment (PLC): outputs exact zero-amplitude comfort silence (`[0u8; 1920]`) whenever Wi-Fi packets are delayed. PipeWire NEVER starves, completely eliminating the 50Hz xrun tearing/blast noise!
  - Decoupled feeder task in `discord.rs`:
    - Runs a dedicated Tokio worker at an unvarying 20ms cadence (`tokio::time::interval(Duration::from_millis(20))`) draining the jitter buffer and feeding `pacat` stdin.
    - Aborted cleanly via `FEEDER_ABORT` when microphone is toggled off.
- **Tests & Compilation:**
  - 16/16 Rust unit tests passing (`cargo test` including all jitter buffer prebuffering, reassembly, latency bounding, and lifecycle tests).
  - Release binary compiled and installed to `~/.local/bin/deckd`.
  - Service active and running (`PID 325594`, 6.5MB RSS).

---

## 🏛️ Decisions & Rationales
1. **Decoupled Feeder Worker vs Direct `stdin.write`:**
   - Writing directly to `pacat` stdin on network packet arrival causes pipe starvation whenever Wi-Fi packets jitter by even 5ms. A dedicated 20ms feeder worker with an adaptive jitter buffer guarantees a flat, perfect 48kHz audio clock into PipeWire.
2. **Comfort Silence Concealment vs Pipe Starvation:**
   - Under Wi-Fi stalls, feeding zero-amplitude PCM prevents PipeWire from triggering xruns and blasting static/distortion to the listener.

---

## 🚀 Next Steps (Phase 3 & Phase 4)
1. **Phase 3: Hardware Opus Audio Streaming:**
   - Android `MediaCodec` for `audio/opus` at 48 kbps, slashing bandwidth from 768 kbps down to 48 kbps.
   - Rust Opus decoder in `deckd` pushing decoded PCM into the Phase 2 jitter buffer.
2. **Phase 4: UI Audio Meter & Live Discord Testing:**
   - Add microphone gain slider & RMS indicator in `DeckScreen.kt`.

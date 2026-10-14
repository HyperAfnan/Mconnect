# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Public Phone Recordings Directory & On-Device Opus Chunk Stitcher Complete ✅)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (Phone Recording Features Complete & Verified ✅)

### 1. Public Phone Storage (`/sdcard/Recordings/desx/`):
- **Problem Solved:** Previously, recordings were saved in the app's private external directory (`/sdcard/Android/data/dev.desx/files/Music/desx_recordings/`), which modern Android scoped storage completely locks away from ordinary users and file managers.
- **Solution:** Migrated to Android's official **`MediaStore.Audio.Media`** API with `RELATIVE_PATH = "Recordings/desx"`.
- **User Experience:** Stitched files (`Discord_Call_<sessionId>.opus`) are created directly in the phone's public `Recordings/desx/` folder. They are immediately indexed by `MediaScannerConnection` and visible in default Voice Recorder, Files (Google Files / Realme / Samsung File Manager), and audio player apps with zero storage permission prompts on Android 10–16.

### 2. On-Device Ogg Opus Chunk Stitcher (`OggOpusStitcher.kt`):
- **Problem Solved:** Naively concatenating Opus chunks byte-for-byte generates a "chained Ogg" bitstream where many Android players stop playback at the first 10-second chunk's EOS header.
- **Solution:** Implemented a zero-dependency, pure Kotlin stream unifier:
  - Keeps `OpusHead` (Page 0) and `OpusTags` (Page 1) from Chunk 0.
  - Strips redundant headers from subsequent chunks (Chunk 1..N).
  - Unifies logical bitstream serial numbers across all pages.
  - Monotonically offsets granule positions (sample timestamps) and sequence numbers.
  - Sets the End-of-Stream (`0x04`) flag exclusively on the final page of the last chunk.
  - Recalculates standard Ogg CRC-32 checksums (`0x04c11db7`) for all modified pages.
  - Automatically deletes intermediate cache chunks (`context.cacheDir/recording_chunks/`) once stitching succeeds.
- **Verified Output:** Decodes cleanly with zero timestamp discontinuities and exact playback duration.

### 3. Android Client Integration (`DeckConnectionManager.kt` & `DeckScreen.kt`):
- **Chunk Ingestion:** Incoming 10-second segments are saved to `context.cacheDir/recording_chunks/<sessionId>/`.
- **Immediate ACK:** Phone acknowledges each chunk via `discord_chunk_ack`, triggering desktop daemon to delete temporary files from `/tmp/desx_recordings/`.
- **Automatic Stitching:** When `chunk.isLast` arrives (upon call end or tapping "Stop Rec"), a background coroutine invokes `OggOpusStitcher.stitchToRecordings()`.
- **Contextual Deck UI:** Contextual Discord Card displays real-time synced chunk counts (`Streaming 10s audio segments to phone • X synced`), and upon completion presents a green banner: `Call saved to Recordings/desx/Discord_Call_<sessionId>.opus (X chunks)`.

### 4. Build & System Status:
- **Rust Unit Tests:** 12/12 passing (`cargo test` in 0.02s).
- **Android Compilation:** Clean single-worker build with Java 21 (`BUILD SUCCESSFUL in 15s`).
- **Live Device:** APK installed and verified on connected test phone (`LBN75TE6ZXMFDAYD`, Android 16).

---

## 🏛️ Decisions & Rationales
1. **Scoped Storage Compliance via MediaStore:**
   - On Android 10+ (API 29–36), direct POSIX file writes to `/sdcard/Recordings/` yield `Permission denied`. Using `MediaStore.Audio.Media.insert()` with `RELATIVE_PATH = "Recordings/desx"` delegates creation to Android's `media_rw` subsystem, providing full public visibility without requiring intrusive permissions.
2. **Pure Kotlin RFC 7845 Ogg Unification:**
   - Unifying Ogg pages in Kotlin avoids bundling heavy native FFmpeg binaries inside the Android app while guaranteeing that default mobile media players play the entire call seamlessly.
3. **Cache-Based Temporary Chunks:**
   - Keeping incoming chunks in `context.cacheDir` ensures that in-progress chunks do not clutter user storage, and makes cleanup safe and atomic.

---

## 🚀 Next Steps (Phone-as-Mic Deep Dive)
1. **Phone-as-Mic Architecture Review:**
   - Hold in-depth conversation with the user to diagnose phone-as-mic issues (packet delivery over WebSocket vs UDP/RTP, latency/jitter buffering, PipeWire virtual source configuration, and audio distortion).
2. **Implement phone-as-mic improvements** based on the collaborative debugging discussion.

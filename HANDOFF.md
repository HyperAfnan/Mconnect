# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Feedback Roadmap — Phase 2 Complete: OBS Sources Management Delivered ✅)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State

### 1. Phase 1 Bug Fixes (Completed & Verified ✅):
- **Command Parameter Extraction:** Fixed nested `params` extraction in `linux/deckd/src/server.rs`, `actions/mod.rs`, and `actions/processes.rs`. Restored instant OBS scene switching and RAM process termination.
- **Android UI Optimistic Updates:** Instant visual selection for OBS scenes and instant removal of terminated tasks in the RAM bottom sheet.

### 2. Phase 2: OBS Sources Management (Completed & Verified ✅):
- **Linux Daemon (`linux/deckd/src/actions/obs.rs`):**
  - Integrated `GetSceneItemList` from OBS-WebSocket v5 to query all scene items/sources in the current program scene.
  - Added `ObsSourceItem` struct (`id`, `name`, `enabled`) to `ObsState` model.
  - Live broadcast of sources attached to 3-second `obs_state` telemetry stream.
  - Allowlisted `obs_toggle_source` action toggles source visibility in OBS via `SetSceneItemEnabled`.
- **Android Client (`android/app/src/main/java/dev/desx/`):**
  - `Protocol.kt`: Added `ObsSourceItemData` and updated `ObsStateData.sources`.
  - `DeckConnectionManager.kt`: Added `toggleObsSource(scene, itemId, enabled)`.
  - `DeckScreen.kt`: Added **"Sources"** row in the contextual OBS Card displaying chips with Eye icons (`Visibility` / `VisibilityOff`). Tapping any source toggles its visibility in OBS in real time.
- **Quality & Verification:**
  - Rust tests: 12/12 passing (`cargo test`).
  - Daemon service: active and running under systemd user service.
  - Android APK: clean build (`BUILD SUCCESSFUL in 17s`) deployed to phone via ADB.
  - Protocol: updated in `protocol/v1.md`.

---

## 📝 Recent Changes
- `linux/deckd/src/actions/obs.rs`: Added `ObsSourceItem`, `GetSceneItemList` query to `query_obs_state`.
- `android/app/src/main/java/dev/desx/model/Protocol.kt`: Added `ObsSourceItemData` and `sources` field.
- `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt`: Added `toggleObsSource`.
- `android/app/src/main/java/dev/desx/MainActivity.kt`: Wired `onToggleObsSource`.
- `android/app/src/main/java/dev/desx/ui/DeckScreen.kt`: Added Sources LazyRow with eye toggle chips.
- `protocol/v1.md`: Updated `obs_state` schema with `sources` array.

---

## 🏛️ Decisions & Rationales
1. **Dynamic Program Scene Querying:**
   - Querying `GetSceneItemList` dynamically for `state.current_scene` ensures the phone always shows the sources belonging to whichever scene is currently live on desktop.
2. **Compact Visual Toggles:**
   - Using Material `Visibility` and `VisibilityOff` icons inside horizontal chips keeps the OBS card compact while providing immediate recognition of visible vs hidden scene elements.

---

## 🚀 Next Steps (Phase 3: Crystal-Clear Phone Microphone Pipeline)
1. **Android `AudioRecord`:** Switch `AudioSource` to `AudioSource.VOICE_COMMUNICATION` to engage Android's native Acoustic Echo Cancellation (AEC), Noise Suppression (NS), and Automatic Gain Control (AGC).
2. **Hardware Filters:** Explicitly attach `android.media.audiofx.NoiseSuppressor` and `AcousticEchoCanceler` to the audio session ID.
3. **Daemon I/O Flush:** Call `stdin.flush()` immediately after writing each audio chunk in `write_phone_mic_chunk` to eliminate pipe buffering jitter and metallic static noise.
4. **Low-Latency Flags:** Launch `pacat` with `--latency-msec=20 --process-time-msec=10`.
5. **Git Commit & Handoff:** Commit Phase 3 and update `HANDOFF.md`.

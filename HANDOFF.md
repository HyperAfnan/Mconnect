# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Feedback Roadmap — Phase 1 Complete: Process Killer & OBS Scene Switcher Fixed ✅)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State

### 1. Phase 1 Bug Fixes (Completed & Verified ✅):
- **Command Parameter Extraction:**
  - Fixed bug in `linux/deckd/src/server.rs`: Properly extract nested `params` from `wire.payload.get("params")` with defensive fallback to `wire.payload`.
  - Added parameter fallback handling in `linux/deckd/src/actions/mod.rs` and `linux/deckd/src/actions/processes.rs` supporting nested objects, strings, `i64`, and `u64`.
  - Fixed OBS scene switching (`obs_set_scene`) and process termination (`process_kill`).
- **Android UI Reactivity & Optimistic Updates:**
  - `DeckScreen.kt`:
    - OBS scene switcher chips now have `pendingObsScene` state with instant visual selection and Snackbar error reporting.
    - RAM Tasks Bottom Sheet: Added `killedPids` list to instantly remove terminated tasks from the UI upon success without waiting for the next telemetry broadcast.
- **Unit Tests & Service Status:**
  - 12/12 unit tests passing in Rust (`cargo test`).
  - Unit tests made resilient to offline OBS / inactive Discord states.
  - Release binary deployed to `~/.local/bin/deckd` and `deckd.service` active.
  - Android APK compiled (`BUILD SUCCESSFUL in 14s`) and deployed to phone via ADB.

---

## 📝 Recent Changes
- `linux/deckd/src/server.rs`: Fixed `params` extraction from `wire.payload`.
- `linux/deckd/src/actions/mod.rs`: Resilient `scene` and `item_id` extraction.
- `linux/deckd/src/actions/processes.rs`: Resilient `pid` extraction across integer types.
- `linux/deckd/src/actions/discord.rs`: Softened unit test assertion for non-active VC.
- `android/app/src/main/java/dev/desx/ui/DeckScreen.kt`: Optimistic scene selection and instant task removal.

---

## 🏛️ Decisions & Rationales
1. **Defensive Parameter Extraction:**
   - Checking both top-level and nested `params` ensures compatibility with both standard v1 protocol messages (`{ "action": "...", "params": { ... } }`) and simplified flat commands.
2. **Optimistic UI Updates on Android:**
   - Rather than waiting up to 3 seconds for the next telemetry packet, updating the local UI state immediately provides a snappy, responsive feel on the phone.

---

## 🚀 Next Steps (Phase 2: OBS Sources Management)
1. **Daemon:** Query `GetSceneItemList` from OBS-WebSocket v5 to retrieve all scene items in the active program scene.
2. **Protocol:** Add `sources: Vec<ObsSourceItem>` to `ObsState` event (`obs_state`).
3. **Android Client:** Add an expandable **Sources** list inside the OBS card with toggle eye icons (`Visibility` / `VisibilityOff`) to control source visibility.
4. **Git Commit & Handoff:** Commit Phase 2 and update `HANDOFF.md`.

# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Complete Feature Documentation Suite Created in `docs/` 📚)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (All Features Documented & Implemented)

### 1. Comprehensive Documentation Suite in `docs/`:
Created dedicated, in-depth architectural and operational documentation files for every single subsystem:
- [`docs/README.md`](docs/README.md): Master feature index, system architecture diagram, and component status matrix.
- [`docs/device-discovery-and-pairing.md`](docs/device-discovery-and-pairing.md): mDNS (`_deck._tcp`), ephemeral QR token verification, Keystore encryption, and mutual authentication.
- [`docs/system-telemetry-and-metrics.md`](docs/system-telemetry-and-metrics.md): CPU/RAM sampling via `sysinfo`, 1Hz WebSocket broadcasting, dynamic color coding.
- [`docs/ram-process-manager.md`](docs/ram-process-manager.md): Memory process inspection, kernel-level safety protections against killing critical daemons, optimistic UI updates.
- [`docs/obs-studio-integration.md`](docs/obs-studio-integration.md): Remote OBS-WebSocket v5 scene switching, interactive source eye toggles, and studio recording controls.
- [`docs/discord-vc-recording.md`](docs/discord-vc-recording.md): Discord call detection, 10s Opus chunk streaming, desktop auto-cleanup, on-device Ogg Opus stitcher, and public `Recordings/desx/` MediaStore export.
- [`docs/phone-as-microphone.md`](docs/phone-as-microphone.md): Virtual `desx_mic` null sink, Android `AudioRecord` VoIP DSP capture, current investigation status, root cause analysis, and UDP/Opus roadmap.
- [`docs/macro-tiles-and-actions.md`](docs/macro-tiles-and-actions.md): 4x3 haptic macro tile grid, volume/MPRIS controls, application launchers, and strict action allowlist.

### 2. Implementation & Build Status:
- **Rust Unit Tests:** 12/12 passing (`cargo test` in 0.02s).
- **Android Compilation:** Clean single-worker build with Java 21 (`BUILD SUCCESSFUL in 15s`).
- **Live Device:** APK installed and verified on connected test phone (`LBN75TE6ZXMFDAYD`, Android 16).

---

## 🏛️ Decisions & Rationales
1. **Modular Documentation per Feature:**
   - Isolating each subsystem into its own document in `docs/` gives developers and agents clean, self-contained reference points for data structures, wire protocol messages, and system-level interactions.
2. **Standardized Architecture Diagrams:**
   - Every feature doc includes Mermaid sequence or flowchart diagrams documenting the exact cross-platform boundary between Android, the Linux daemon, and system daemons (PipeWire, OBS, D-Bus).

---

## 🚀 Next Steps (Phone-as-Mic Conversation & Debugging)
1. **Engage with User on Phone-as-Mic Diagnosis:**
   - Review observed noise characteristics (e.g., buffer underrun buzzing vs. static vs. silence).
   - Test audio source (`AudioSource.MIC` vs `VOICE_COMMUNICATION` with `MODE_IN_COMMUNICATION`).
   - Discuss architectural upgrade to dedicated UDP transport with Opus compression.

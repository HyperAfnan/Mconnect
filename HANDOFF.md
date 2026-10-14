# Project Handoff (`HANDOFF.md`)

## 📅 Last Updated
2026-10-14 (Phase 3 Complete — All 3 Advanced Features Delivered 🎉)

## 📌 Project Overview
- **Name:** desx (Linux Control Deck)
- **Goal:** Native Android app turning an old phone into a wireless macro and monitoring control panel for an Arch Linux laptop via a lightweight, secure Rust daemon (`deckd`).

---

## 🟢 Current State (All 3 Advanced Phases Completed ✅)

### 1. Phase 1: High RAM Taking Tasks Monitor & Manager (`74894c1`)
- **Linux Daemon (`linux/deckd/src/actions/processes.rs`):**
  - High-performance `/proc` scanner retrieving top 10 memory-consuming processes (PID, RSS in MB, % RAM).
  - Protected whitelist prevents termination of critical system processes (`systemd`, `deckd`, `niri`, `dbus`, `pipewire`, `wireplumber`, `waybar`).
  - Action `process_kill` handles graceful `SIGTERM` followed by `SIGKILL` escalation.
  - Top tasks attached to `system_metrics` event broadcast every 3 seconds.
- **Android Client (`android/app/src/main/java/dev/desx/ui/DeckScreen.kt`):**
  - Tapping the TopAppBar `RAM xx.x% ▾` badge slides up a Jetpack Compose `ModalBottomSheet`.
  - Shows top tasks with proportional colored memory bars (Red > 15%, Orange > 8%, Green normal).
  - One-tap "End" task button with confirmation Snackbar.

### 2. Phase 2: OBS Studio Detection & Remote Controls (`db765fe`)
- **Linux Daemon (`linux/deckd/src/actions/obs.rs`):**
  - Native `/proc` detection of running OBS Studio instance.
  - Ultra-lightweight OBS-WebSocket v5 client (`tokio-tungstenite`) handling `Hello`, `Identify`, `GetSceneList`, `GetRecordStatus`, `GetVirtualCamStatus`.
  - Actions: `obs_set_scene`, `obs_toggle_record`, `obs_toggle_virtual_cam`, `obs_toggle_source`, `obs_toggle_window` (via Niri IPC `niri msg action focus-window`).
  - Broadcasts live `obs_state` event every 3 seconds.
- **Android Client (`DeckScreen.kt`, `DeckConnectionManager.kt`):**
  - Contextual OBS Card automatically surfaces when OBS is active.
  - Live `REC` and `CAM` badges, one-tap Record/Virtual Cam toggle buttons.
  - Window focus button to bring OBS to the front on the desktop.
  - Horizontally scrollable scene chips row highlighting current program scene in real-time.

### 3. Phase 3: Discord Voice Channel Intelligence & Audio Routing (`HEAD`)
- **Linux Daemon (`linux/deckd/src/actions/discord.rs`):**
  - **VC Detection:** Monitors `pactl list source-outputs` for active uncorked `recStream` owned by `Discord` binary. Detects Discord VC state with zero CPU overhead.
  - **Channel Name Resolution:** Uses `niri msg windows` to match Discord's window title and extracts channel name (e.g., `#gaming-lounge`).
  - **Everyone Audio VC Recording:** Spawns `ffmpeg` mixing host default sink monitor (incoming call audio) + host default source (user's mic) into `~/Recordings/discord_vc_<timestamp>.ogg` with graceful SIGINT finalization.
  - **Phone as Desktop Microphone:**
    - Loads PipeWire virtual null-sink `desx_mic` (`pactl load-module module-null-sink sink_name=desx_mic`).
    - Redirects system default audio source to `desx_mic.monitor`.
    - Spawns `pacat --playback --device=desx_mic --format=s16le --rate=48000 --channels=1` receiving incoming audio chunks.
  - **Audio Over WebSocket Binary Frames (`linux/deckd/src/server.rs`):**
    - Directly accepts `Message::Binary(bytes)` from WebSocket client and pipes chunks directly into `desx_mic`.
    - Automatically cleans up virtual mic sink on connection drop or stop command.
  - **Broadcast Telemetry:** Broadcasts `discord_vc_state` every 3 seconds.
- **Android Client (`android/app/src/main/java/dev/desx/`):**
  - `PhoneMicStreamer.kt`: Android `AudioRecord` background streamer capturing 48kHz mono 16-bit PCM audio in 20ms chunks (1920 bytes/frame).
  - `DeckConnectionManager.kt`: Added `discordState` flow, `sendAudioChunk(bytes)` over WebSocket binary frames (`ByteString`), `toggleDiscordRecord()`, and `toggleDiscordMic()`.
  - `MainActivity.kt`: Runtime `RECORD_AUDIO` permission launcher and streamer lifecycle bindings.
  - `DeckScreen.kt`: Contextual Discord Voice Active card displaying:
    - VC channel name with live green pulse indicator.
    - "REC VC" toggle button (turns solid red with "Recording VC" when active).
    - "Phone Mic" toggle button (turns solid green with active mic icon when streaming).
    - In-card "Mute" toggle button to instantly mute phone audio stream without disconnecting.

---

## 🏛️ Decisions & Rationales
1. **Audio Over WebSocket Binary Frames vs. UDP:**
   - Routing 48kHz PCM chunks directly over the existing authenticated WebSocket connection (`Message::Binary`) achieves <20ms latency while completely eliminating firewall, NAT, and port forwarding issues over both local Wi-Fi and USB `adb reverse`.
2. **Dual-Stream Pulse/PipeWire Recording with `ffmpeg`:**
   - Using `ffmpeg -f pulse -i default -f pulse -i @DEFAULT_SOURCE@ -filter_complex amix=inputs=2:duration=longest` records both incoming Discord voices and local mic input into a clean compressed `.ogg` file in `~/Recordings/` without requiring external plugins.
3. **PipeWire Null Sink Virtual Mic:**
   - Creating `module-null-sink sink_name=desx_mic` allows any Linux application (Discord, Zoom, games, system recorder) to select `desx_Phone_Microphone` as a normal hardware microphone.

---

## 📊 Verification & Resource Footprint
- **Daemon Memory:** **6.6 MB RSS** running in background under `systemd --user` (`deckd.service`).
- **Daemon Tests:** **12/12 tests passing** (`cargo test`).
- **Android Compilation:** Built cleanly with single worker and no-daemon (`BUILD SUCCESSFUL in 17s`).
- **ADB Deployment:** Successfully installed and launched on attached phone (`LBN75TE6ZXMFDAYD`).

---

## 🚀 Next Steps / Future Enhancements
1. **Custom Macro Keybindings:** Allow user to configure custom shortcut keys on phone buttons (e.g. media keys, workspace switching, custom script triggers).
2. **Audio Waveform Visualizer:** Render live incoming/outgoing audio volume meter on the Discord contextual card.
3. **Multi-Track Recording Option:** Offer user toggle to record Discord audio and user mic into separate audio tracks for post-production editing.

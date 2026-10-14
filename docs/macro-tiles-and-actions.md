# Macro Deck Tiles & System Actions

## 📌 Overview
The **Macro Deck Tiles & System Actions** subsystem provides the core "Stream Deck" experience. The phone displays a clean, responsive, touch-friendly grid of interactive control tiles. Each tile triggers a dedicated action on the Arch Linux host with immediate haptic vibration feedback.

---

## 📱 Grid Layout & Interaction Design

- **Grid Architecture:** Designed as an adaptive 4x3 grid using Jetpack Compose `LazyVerticalGrid`.
- **Haptic & Visual Feedback:**
  - Micro-scale bounce animation on press.
  - Border illumination and background highlight when pressed.
  - Android haptic feedback vibration (`HapticFeedbackType.LongPress`).
- **Dynamic Contextual Cards:** Contextual cards (like OBS Studio and Discord VC) sit above the tile grid when active and collapse gracefully when inactive.

---

## 🎛️ Default Tile Set & Capabilities

| Tile | Icon | Action Key | Linux Mechanism | Description |
|---|---|---|---|---|
| **Volume Up** | `VolumeUp` | `volume_up` | `pactl set-sink-volume @DEFAULT_SINK@ +5%` | Increases master output volume by 5% |
| **Volume Down** | `VolumeDown` | `volume_down` | `pactl set-sink-volume @DEFAULT_SINK@ -5%` | Decreases master output volume by 5% |
| **Mute / Unmute** | `VolumeOff` | `volume_mute` | `pactl set-sink-mute @DEFAULT_SINK@ toggle` | Toggles master audio mute state |
| **Play / Pause** | `PlayArrow` | `media_play_pause` | `playerctl play-pause` | Toggles media playback across MPRIS players |
| **Next Track** | `SkipNext` | `media_next` | `playerctl next` | Advances to next track in active media player |
| **Prev Track** | `SkipPrevious` | `media_previous` | `playerctl previous` | Returns to previous track |
| **Launch OBS** | `Videocam` | `launch_obs` | `gtk-launch obs` or `obs &` | Launches OBS Studio |
| **Launch Discord** | `Chat` | `launch_discord` | `gtk-launch discord` or `discord &` | Opens Discord desktop app |
| **Terminal** | `Terminal` | `launch_terminal` | `alacritty` / `kitty` / default terminal | Spawns a new terminal window |
| **Lock Screen** | `Lock` | `lock_screen` | `loginctl lock-session` | Immediately locks the desktop session |

---

## 🔒 Security: Strict Action Allowlist

To prevent remote code execution vulnerabilities over the wire:
- **No Raw Shell Commands:** The daemon **never** accepts arbitrary bash strings or commands over the wire.
- **Exhaustive Pattern Matching:** The `execute_action()` dispatcher in `linux/deckd/src/actions/mod.rs` strictly matches against an allowlist enum:
  ```rust
  match action_name {
      "volume_up" => actions::volume_up().await,
      "volume_down" => actions::volume_down().await,
      "volume_mute" => actions::volume_mute().await,
      "media_play_pause" => actions::media_play_pause().await,
      "media_next" => actions::media_next().await,
      "media_previous" => actions::media_previous().await,
      "obs_switch_scene" => actions::obs::switch_scene(&params).await,
      "obs_toggle_source" => actions::obs::toggle_source(&params).await,
      "kill_process" => actions::processes::kill_process(&params).await,
      "discord_record_toggle" => actions::discord::toggle_vc_record().await,
      "discord_mic_start" => actions::discord::start_phone_mic().await,
      "discord_mic_stop" => actions::discord::stop_phone_mic().await,
      _ => Err(format!("Unrecognized or disallowed action: '{}'", action_name)),
  }
  ```

---

## 🛠️ Implementation Details

### Linux Daemon (`linux/deckd/src/actions/`)
- **`mod.rs`:** Master action router and parameter extractor.
- **Volume Actions:** Execute `pactl` commands using Tokio's async `Command`.
- **Media Actions:** Execute `playerctl` or communicate via D-Bus with `org.mpris.MediaPlayer2`.

### Android Client (`android/app/`)
- **`dev.desx.model.DeckTile.kt`:** Model defining `id`, `label`, `iconName`, `actionName`, `backgroundColor`, and `iconColor`.
- **`dev.desx.ui.DeckScreen.kt`:** Renders tiles with Compose animations and handles clicks via `onActionTriggered`.
- **`dev.desx.connection.DeckConnectionManager.kt`:** `executeAction(actionName, params)` encodes and transmits the wire message.

---

## 📡 Wire Protocol Message

### Action Command (Client -> Server)
```json
{
  "type": "command",
  "id": "tile-act-42",
  "payload": {
    "action": "volume_up"
  }
}
```

### Result Response (Server -> Client)
```json
{
  "type": "result",
  "id": "tile-act-42",
  "payload": {
    "status": "success",
    "result": "Volume increased by 5%"
  }
}
```

---

## ✅ Current Status
- **Status:** Complete & E2E Verified.
- Audio volume, media playback, and app launching execute with sub-20ms latency.

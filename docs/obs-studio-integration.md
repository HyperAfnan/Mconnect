# OBS Studio Remote Control

## 📌 Overview
The **OBS Studio Remote Control** integration turns the mobile phone into an intelligent, contextual production switcher. Whenever OBS Studio is opened on the Arch Linux desktop:
1. A specialized **OBS Control Card** dynamically slides into view at the top of the Android Deck.
2. The card displays live streaming/recording statuses, a **Scene Switcher** row, an interactive **Source Visibility** row, and studio action triggers.
3. When OBS Studio is closed on the desktop, the card automatically disappears from the phone screen.

---

## 🎛️ Key Features

### 1. Scene Switcher
- Displays all available scenes configured in the active OBS profile (`GetSceneList`).
- Highlights the current program scene in high-contrast primary accent.
- Tapping any scene chip switches OBS to that scene instantaneously (`SetCurrentProgramScene`) with optimistic UI feedback.

### 2. Live Scene Sources / Item Toggles
- Queries all items inside the active scene (`GetSceneItemList`).
- Renders each source with an interactive Eye icon (`Visibility` when enabled, `VisibilityOff` when hidden).
- Tapping any source toggles its visibility in the video output in real time via `SetSceneItemEnabled`.

### 3. Studio Action Triggers
- **Record Button:** Toggles video recording on the host (`ToggleRecord`). Shows live flashing red state when recording.
- **Stream Button:** Toggles live streaming (`ToggleStream`).
- **Virtual Camera Button:** Starts or stops the OBS Virtual Camera (`ToggleVirtualCam`), enabling OBS output in Discord, Zoom, or Google Meet.

---

## 🏗️ Architecture & Protocol Flow

```mermaid
flowchart TD
    OBS["OBS Studio (obs-websocket v5 :4455)"] <===>|obws crate| Daemon["deckd Daemon"]
    Daemon -->|obs_state event every 3s| Phone["Android Deck Screen"]
    Phone -->|obs_switch_scene { scene }| Daemon
    Phone -->|obs_toggle_source { scene, item_id, enabled }| Daemon
    Phone -->|obs_toggle_record / stream| Daemon
    Daemon -->|SetCurrentProgramScene| OBS
    Daemon -->|SetSceneItemEnabled| OBS
    Daemon -->|ToggleRecord / ToggleStream| OBS
```

---

## 🛠️ Implementation Details

### Linux Daemon (`linux/deckd/`)
- **`src/actions/obs.rs`:**
  - Connects to OBS-WebSocket v5 on `localhost:4455` using the `obws` crate.
  - Automatically recovers connection if OBS is restarted.
  - `query_obs_state()`: Fetches recording state, streaming state, virtual camera state, scene list, current program scene, and the list of scene items (`ObsSourceItem { id, name, enabled }`).
  - Actions implemented:
    - `obs_switch_scene(scene_name)`
    - `obs_toggle_source(scene_name, item_id, enabled)`
    - `obs_toggle_record()`
    - `obs_toggle_stream()`
    - `obs_toggle_virtual_cam()`
- **`src/server.rs`:**
  - Dispatches `obs_state` events every 3 seconds to active Android clients.

### Android Client (`android/app/`)
- **`dev.desx.model.Protocol.kt`:**
  - Defines `ObsStateData` and `ObsSourceItemData`:
    ```kotlin
    @Serializable
    data class ObsStateData(
        val is_running: Boolean,
        val is_recording: Boolean = false,
        val is_streaming: Boolean = false,
        val is_virtual_cam_active: Boolean = false,
        val current_scene: String? = null,
        val scenes: List<String> = emptyList(),
        val sources: List<ObsSourceItemData> = emptyList()
    )

    @Serializable
    data class ObsSourceItemData(
        val id: Long,
        val name: String,
        val enabled: Boolean
    )
    ```
- **`dev.desx.ui.DeckScreen.kt`:**
  - Renders the contextual OBS Studio Card with:
    - Status pills for REC, LIVE, and V-CAM.
    - `LazyRow` for scenes with optimistic scene selection state (`pendingObsScene`).
    - `LazyRow` for scene sources with toggleable Eye icons.
- **`dev.desx.connection.DeckConnectionManager.kt`:**
  - Exposes helper methods: `switchObsScene()`, `toggleObsSource()`, `toggleObsRecord()`, `toggleObsStream()`, `toggleObsVirtualCam()`.

---

## 📡 Wire Protocol Messages

### 1. `obs_state` Event (Server -> Client)
```json
{
  "type": "event",
  "payload": {
    "event_type": "obs_state",
    "data": {
      "is_running": true,
      "is_recording": false,
      "is_streaming": false,
      "is_virtual_cam_active": true,
      "current_scene": "Gameplay",
      "scenes": ["Starting Soon", "Gameplay", "BRB", "Just Chatting"],
      "sources": [
        { "id": 1, "name": "Game Capture", "enabled": true },
        { "id": 2, "name": "Facecam", "enabled": true },
        { "id": 3, "name": "Chat Overlay", "enabled": false }
      ]
    }
  }
}
```

### 2. `obs_switch_scene` Command (Client -> Server)
```json
{
  "type": "command",
  "id": "cmd-obs-1",
  "payload": {
    "action": "obs_switch_scene",
    "params": {
      "scene": "BRB"
    }
  }
}
```

### 3. `obs_toggle_source` Command (Client -> Server)
```json
{
  "type": "command",
  "id": "cmd-obs-2",
  "payload": {
    "action": "obs_toggle_source",
    "params": {
      "scene": "Gameplay",
      "item_id": 2,
      "enabled": false
    }
  }
}
```

---

## ✅ Current Status
- **Status:** Complete & E2E Verified.
- Scene switching, source eye toggles, and recording controls work instantaneously with zero UI lag.

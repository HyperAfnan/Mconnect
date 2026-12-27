# Dux Modular Shell Plugin (`dux-plugin`)

| | |
|---|---|
| **Audience** | Desktop users, shell contributors, plugin packagers |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep, 2026-12-28 |
| **Source of truth** | `dux-plugin/`, `dux-plugin/plugin.json`, `dux-plugin/hyperafnan-mconnect.json`, `~/.config/dms/plugins/mconnect` |

The MConnect Dux Modular Shell plugin is a Qt 6 / QML extension for Dux Modular Shell (DMS 2.2.0+). It integrates MConnect into the top/side bar (DankBar) and the Control Center. It reads atomic daemon state from `$XDG_RUNTIME_DIR/mconnect-state.json` via `Quickshell.Io.FileView`, and runs short-lived `mconnect` / `systemctl` subprocesses for interactive actions.

---

## 1. Architectural Role & Surfaces

```mermaid
flowchart TD
    subgraph Daemon["mconnect (Rust)"]
        RS["runtime_state.rs"]
        CLI["mconnect CLI (--json)"]
    end

    subgraph FileSystem["XDG_RUNTIME_DIR"]
        StateFile["mconnect-state.json (atomic write-and-rename)"]
        QrFile["mconnect-qr.png"]
    end

    subgraph DuxPlugin["Dux Shell Plugin (dux-plugin)"]
        Service["MConnectService.qml (FileView)"]
        BarPill["DankBar Widget (MConnectWidget.qml)"]
        CCWidget["Control Center Tile (ccWidget*)"]
        CCDetail["Control Center Drawer (ccDetailContent)"]
        Popout["Bar Popout Drawer (popoutContent)"]
    end

    RS -->|atomic rename| StateFile
    StateFile -->|watchChanges| Service
    Service --> BarPill
    Service --> CCWidget
    Service --> CCDetail
    Service --> Popout
    CCDetail -->|mconnect pair --qr-file| QrFile
    CCDetail -->|mconnect CLI / systemctl| CLI
    Popout -->|mconnect pair --qr-file| QrFile
    Popout -->|mconnect CLI / systemctl| CLI
```

The plugin exposes two presentation topologies in DMS:

1. **DankBar Pill Widget (`horizontalBarPill` & `verticalBarPill`):**
   - Shows connectivity status dot (connected, pairing, recording, offline/idle) and optional phone model name.
   - Displays active peripheral badges/toggles (webcam, microphone, recording) on the horizontal bar pill.
   - Clicking opens the popout drawer (`popoutWidth: Theme.listItemHeight * 7 + Theme.spacingXL`, `popoutHeight: Theme.listItemHeight * 8 + Theme.spacingM` when pairing, `Theme.listItemHeight * 9 + Theme.spacingXL + Theme.spacingM` otherwise) with peripheral controls, pairing prompts, and device management.
   - Optional auto-hide when disconnected via plugin settings.

2. **Control Center Integration (`ccWidget*` & `ccDetailContent`):**
   - Appears in the Control Center quick-settings grid as an action tile (`plugin_mconnect`).
   - Displays connection status (`Offline`, `Pairing request`, connected phone name, `Pairing...`, or `Ready`).
   - Clicking opens the expanded detail drawer (`ccDetailHeight: Theme.listItemHeight * 9 + Theme.spacingL`) directly inside the Control Center.

---

## 2. Communication Model

### Runtime State Sync (`Quickshell.Io.FileView`)

The daemon atomically publishes state to `$XDG_RUNTIME_DIR/mconnect-state.json` (fallback `/run/user/1000/mconnect-state.json` in `MConnectService.qml`):

```json
{
  "running": true,
  "daemon_id": "495fe98a-15eb-4b8e-988d-414d250379cf",
  "friendly_name": "archlinux",
  "hostname": "archlinux",
  "port": 8765,
  "video_port": 8766,
  "connected": true,
  "connected_count": 1,
  "client": {
    "device_id": "33253c55-8489-4a3e-89af-0fc07fa5fa28",
    "device_name": "realme RMX3868",
    "ip": "192.168.0.110",
    "connected_at": 1794371518
  },
  "camera": {
    "active": false,
    "device": "/dev/video10",
    "resolution": "1920x1080",
    "fps": 30
  },
  "audio": {
    "mic_active": false,
    "recording_active": false,
    "headphone_active": false
  },
  "wireless_adb": {
    "enabled": false,
    "connected": false,
    "endpoint": null,
    "state": "disconnected",
    "message": "Wireless Debugging disabled on phone"
  },
  "screen_share": {
    "active": false,
    "serial": null,
    "endpoint": null,
    "pid": null,
    "state": "idle",
    "message": "Screen sharing stopped"
  },
  "pending_pairing": null,
  "last_clipboard_snippet": "https://github.com/...",
  "paired_devices_count": 1,
  "last_updated": 1794371519
}
```

In `services/MConnectService.qml`:
- `FileView` (`watchChanges: true`, `blockAllReads: true`) triggers `reloadState()` when the file changes.
- `reloadState()` compares raw file text against `lastStateRaw` before parsing JSON and updating reactive properties.

### Subprocess Execution for Discrete Actions

`MConnectService.qml` spawns `Quickshell.Io.Process` instances for:
- **List paired devices:** `mconnect devices --json`
- **Revoke device:** `mconnect devices --revoke <device_id> --json`
- **Start QR pairing:** `mconnect pair --timeout <seconds> --qr-file <XDG_RUNTIME_DIR>/mconnect-qr.png --json` (falls back to `/tmp/mconnect-qr.png` if `XDG_RUNTIME_DIR` is unset)
- **Approve / deny pairing request:** `mconnect pair --approve [request_id]` / `mconnect pair --deny [request_id]`
- **Wireless ADB:** `mconnect adb connect`, `mconnect adb disconnect`, `mconnect adb pair <code>`
- **Screen share:** `mconnect screen start [--max-size ... --max-fps ... --bitrate ... --no-audio --turn-screen-off --new-display]` / `mconnect screen stop`
- **Hardware toggles:** `mconnect toggle mic`, `mconnect toggle record`, `mconnect toggle camera`
- **Restart daemon:** `systemctl --user restart mconnect.service`

*(Known open hardening items are tracked in GitHub Issues, including passing ADB pairing codes via `--stdin` instead of argv and surfacing subprocess stderr in the UI.)*

---

## 3. UI Component Architecture

| Component | Path | Responsibility |
|---|---|---|
| `MConnectWidget.qml` | `MConnectWidget.qml` | Root `PluginComponent`. Implements DankBar pills, popout drawer, and Control Center tile + detail drawer. |
| `MConnectService.qml` | `services/MConnectService.qml` | QML singleton managing state sync, QR path, and CLI subprocesses. |
| `DeviceHeader.qml` | `components/DeviceHeader.qml` | Status card showing phone icon, connection state, IP, port, and daemon restart action. |
| `HardwareStatusCard.qml` | `components/HardwareStatusCard.qml` | Controls and status chips for Virtual Webcam, Phone Mic, Mic Recording, Wireless ADB, Screen Share, and Clipboard Sync. |
| `PendingPairingCard.qml` | `components/PendingPairingCard.qml` | Interactive Approve / Deny prompt when `pending_pairing` is present in state JSON. |
| `PairedDevicesSheet.qml` | `components/PairedDevicesSheet.qml` | Trusted devices list with device ID, refresh/revoke actions, and pairing trigger. |
| `PairingModal.qml` | `components/PairingModal.qml` | QR pairing dialog displaying `mconnect-qr.png` and a countdown computed from `pairingExpiresAt` in `MConnectService`. |
| `MConnectSettings.qml` | `MConnectSettings.qml` | Plugin settings UI (show device name in bar, hide when disconnected). |

---

## 4. Control Center Integration

From `dux-plugin/MConnectWidget.qml`:

```qml
PluginComponent {
    id: root

    ccWidgetIcon: {
        if (!MConnectService.daemonRunning) return "phonelink_off";
        if (MConnectService.connected) return "smartphone";
        return "phonelink";
    }
    ccWidgetPrimaryText: "MConnect"
    ccWidgetSecondaryText: {
        if (!MConnectService.daemonRunning) return "Offline";
        if (MConnectService.hasPendingPairing) return "Pairing request";
        if (MConnectService.connected) return MConnectService.clientName || "Connected";
        if (MConnectService.isPairing) return "Pairing...";
        return "Ready";
    }
    ccWidgetIsActive: MConnectService.connected
    ccWidgetIsToggle: false
    ccDetailHeight: Theme.listItemHeight * 9 + Theme.spacingL

    ccDetailContent: Component {
        ScrollView {
            anchors.fill: parent
            clip: false
            ScrollBar.horizontal.policy: ScrollBar.AlwaysOff
            ScrollBar.vertical.policy: ScrollBar.AlwaysOff

            Column {
                width: parent.width
                spacing: Theme.spacingM

                PendingPairingCard {
                    visible: MConnectService.hasPendingPairing
                    width: parent.width
                }

                PairingModal {
                    visible: MConnectService.isPairing
                    width: parent.width
                }

                Column {
                    visible: !MConnectService.isPairing
                    width: parent.width
                    spacing: Theme.spacingM

                    DeviceHeader { width: parent.width }
                    HardwareStatusCard { width: parent.width }
                    PairedDevicesSheet { width: parent.width }
                }
            }
        }
    }
}
```

---

## 5. Configuration & Registry Packaging

### Plugin Manifest (`dux-plugin/plugin.json`)

```json
{
  "id": "mconnect",
  "name": "MConnect",
  "description": "Desktop companion for the author's own MConnect Android app and Linux daemon (distinct from KDE Connect/Valent): phone status, QR pairing, virtual webcam and mic, clipboard sync, wireless ADB, screen sharing, audio bridge, desktop-audio recording to the phone, and trusted-device management. The daemon listens on and broadcasts over the LAN; a paired phone can lock the session, kill processes, and control OBS. Requires the separate mconnect Linux daemon (AUR: mconnect-bin, GitHub Releases, or built from source per dux-plugin/README.md) and the paired Android app; the plugin does nothing without the daemon",
  "version": "1.0.0",
  "author": "Afnan",
  "icon": "phonelink",
  "type": "widget",
  "capabilities": [
    "dankbar-widget",
    "control-center"
  ],
  "component": "./MConnectWidget.qml",
  "settings": "./MConnectSettings.qml",
  "requires_dms": ">=2.2.0",
  "dependencies": [
    "mconnect",
    "systemd",
    "ffmpeg",
    "v4l2loopback",
    "scrcpy",
    "adb",
    "wl-clipboard",
    "pactl",
    "pacat",
    "parec",
    "notify-send",
    "wpctl",
    "amixer",
    "xclip",
    "which",
    "niri"
  ],
  "permissions": [
    "settings_read",
    "settings_write",
    "process"
  ],
  "license": "GPL-3.0-only"
}
```

### Upstream Registry Metadata (`dux-plugin/hyperafnan-mconnect.json`)

Submitted to `duxlabs-dev/dux-plugin-registry` as `plugins/hyperafnan-mconnect.json`:

```json
{
    "id": "mconnect",
    "name": "MConnect",
    "capabilities": ["dankbar-widget", "control-center"],
    "category": "utilities",
    "repo": "https://github.com/HyperAfnan/Mconnect",
    "path": "dux-plugin",
    "author": "Afnan",
    "description": "Desktop companion for the author's own MConnect Android app and Linux daemon (distinct from KDE Connect/Valent): phone status, QR pairing, virtual webcam and mic, clipboard sync, wireless ADB, screen sharing, audio bridge, desktop-audio recording to the phone, and trusted-device management. The daemon listens on and broadcasts over the LAN; a paired phone can lock the session, kill processes, and control OBS. Requires the separate mconnect Linux daemon (AUR: mconnect-bin, GitHub Releases, or built from source per dux-plugin/README.md) and the paired Android app; the plugin does nothing without the daemon",
    "dependencies": ["mconnect", "systemd", "ffmpeg", "v4l2loopback", "scrcpy", "adb", "wl-clipboard", "pactl", "pacat", "parec", "notify-send", "wpctl", "amixer", "xclip", "which", "niri"],
    "compositors": ["any"],
    "requires_dms": ">=2.2.0",
    "distro": ["arch", "any"],
    "screenshot": "https://raw.githubusercontent.com/HyperAfnan/Mconnect/main/docs/assets/dms-expanded-dark.png"
}
```

---

## 6. Installation & Hot-Reloading

### Manual Installation (Development)

From the repository root, symlink `dux-plugin` into the DMS plugins directory:

```bash
mkdir -p ~/.config/dms/plugins
ln -sfn "$(pwd)/dux-plugin" ~/.config/dms/plugins/mconnect
```

### Enable in DMS Configuration (`~/.config/dms/settings.json`)

1. **DankBar:** add `"mconnect"` to `barConfigs[0].rightWidgets`:
   ```json
   {
     "id": "mconnect",
     "enabled": true
   }
   ```
2. **Control Center:** add `"plugin_mconnect"` to `controlCenterWidgets`:
   ```json
   {
     "id": "plugin_mconnect",
     "enabled": true,
     "w": 4,
     "h": 1
   }
   ```

### IPC Commands

```bash
# Verify plugin is loaded
dms ipc call plugins status mconnect

# Reload after code changes without restarting DMS
dms ipc call plugins reload mconnect

# Open Control Center with MConnect detail view
dms ipc call control-center openWith plugin_mconnect

# Check DankBar widget list
dms ipc call widget list
```

---

## 7. Failure Modes

| Symptom | Cause | Solution |
|---|---|---|
| Widget shows offline / `mconnect.service stopped` | `mconnect.service` is not running | Run `systemctl --user start mconnect.service` |
| QR code does not render in Pairing Modal | `mconnect pair --qr-file` failed or `$XDG_RUNTIME_DIR` is not writable | Run `mconnect pair --qr-file "$XDG_RUNTIME_DIR/mconnect-qr.png" --json` to inspect errors |
| Control Center tile does not appear | `plugin_mconnect` missing from `controlCenterWidgets` | Enable widget in DMS Control Center settings or add entry in `settings.json` |
| QML syntax error on reload | Optional chaining (`?.`) or invalid anchor inside `Column` | Run `qmllint dux-plugin/*.qml dux-plugin/*/*.qml` and check `journalctl --user -u dms -f` |

---

## 8. Verification

1. Start `mconnect.service` and confirm `$XDG_RUNTIME_DIR/mconnect-state.json` exists with mode `0600`.
2. Run `dms ipc call plugins reload mconnect` and confirm `PLUGIN_RELOAD_SUCCESS: mconnect`.
3. Run `dms ipc call control-center openWith plugin_mconnect` and confirm the expanded drawer shows device status, peripherals, and trusted devices.
4. Connect a paired phone over Wi-Fi and verify the tile updates to the device name and `Connected`.
5. Trigger pairing and verify `$XDG_RUNTIME_DIR/mconnect-qr.png` is generated and rendered inside `PairingModal`.

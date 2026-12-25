# Dux Modular Shell Plugin (`dux-plugin`)

| | |
|---|---|
| **Audience** | Desktop users, shell contributors, plugin packagers |
| **Status** | Implemented & Live Verified |
| **Verified against** | `29bb5ce` + live Arch Linux / Dux Shell 2.1.0, 2026-11-11 |
| **Source of truth** | `dux-plugin/`, `dux-plugin/plugin.json`, `~/.config/dms/plugins/mconnect` |

The MConnect Dux Modular Shell plugin is a native Qt 6 / QML extension for Dux Modular Shell (DMS 2.1.0+). It integrates MConnect directly into the desktop shell across two primary surfaces: the top bar (DankBar) and the Control Center. The plugin operates entirely without periodic polling, relying on kernel inotify file events and supervised subprocesses to monitor daemon state, manage paired phones, and trigger dynamic QR pairing.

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
    end

    subgraph DuxPlugin["Dux Shell Plugin (dux-plugin)"]
        Service["MConnectService.qml (Quickshell FileView)"]
        BarPill["DankBar Widget (MConnectWidget.qml)"]
        CCWidget["Control Center Tile (ccWidget*)"]
        CCDetail["Control Center Drawer (ccDetailContent)"]
        Popout["Bar Popout Drawer (popoutContent)"]
    end

    RS -->|atomic inotify| StateFile
    StateFile -->|zero-polling watchChanges| Service
    Service --> BarPill
    Service --> CCWidget
    Service --> CCDetail
    Service --> Popout
    CCDetail -->|mconnect pair --json / dms qr| CLI
    CCDetail -->|mconnect devices --revoke| CLI
    Popout -->|mconnect pair --json / dms qr| CLI
```

The plugin exposes two presentation topologies in DMS:

1. **DankBar Pill Widget (`horizontalBarPill` & `verticalBarPill`):**
   - Displays real-time device connectivity dot (🟢 connected, ⚪ ready, 🔴 offline).
   - Shows device name (e.g. `realme RMX3868`) and active peripheral badges (📷 webcam, 🎙️ mic).
   - Clicking opens a Material 3 popout drawer with peripheral cards and device management.
   - Configurable auto-hide when offline via plugin settings.

2. **Control Center Integration (`ccWidget*` & `ccDetailContent`):**
   - Natively appears in the Control Center quick-settings grid as an action tile.
   - Shows connection status and connected model name.
   - Tapping the tile expands the full MConnect detail page inside the Control Center drawer without needing a separate popout window.
   - Users can choose to display MConnect on the DankBar, in the Control Center, or on both.

---

## 2. Communication Model: Zero-Polling Architecture

In alignment with the MConnect core principle of minimal idle footprint (< 20MB RSS), the plugin executes zero timer-based polling loops.

### Runtime State Inotify via `Quickshell.Io.FileView`

The daemon atomically publishes its state to `$XDG_RUNTIME_DIR/mconnect-state.json` using a temporary file and atomic rename:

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
    "ip_address": "192.168.0.110",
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
    "headphone_active": false
  },
  "last_clipboard_snippet": "https://github.com/...",
  "paired_devices_count": 1,
  "last_updated": 1794371519
}
```

In `services/MConnectService.qml`:
- `FileView` monitors `/run/user/<uid>/mconnect-state.json` with `watchChanges: true`.
- The Linux kernel triggers an inotify event upon file update, causing `onFileChanged` to parse the new JSON data instantly.
- UI elements update reactively via property bindings.

### Subprocess Execution for Discrete Actions

When interactive actions occur (pairing or device revocation), `MConnectService.qml` uses `Quickshell.Io.Process` to run short-lived CLI commands:
- **List Paired Devices:** `mconnect devices --json`
- **Revoke Device:** `mconnect devices --revoke <device_id> --json`
- **Initiate Pairing:** `mconnect pair --json`
- **Render QR Code:** `dms qr "<qr_payload>" /tmp/mconnect_qr.png`

---

## 3. UI Component Architecture

The plugin is structured into modular QML components in `dux-plugin/`:

| Component | Path | Responsibility |
|---|---|---|
| `MConnectWidget.qml` | `MConnectWidget.qml` | Root `PluginComponent`. Implements DankBar pills, popout drawer, and Control Center tile + detail view. |
| `MConnectService.qml` | `services/MConnectService.qml` | QML singleton. Encapsulates state synchronization, process execution, and error handling. |
| `DeviceHeader.qml` | `components/DeviceHeader.qml` | Status card displaying phone icon, connection indicator pill, IP, port, and uptime. |
| `HardwareStatusCard.qml` | `components/HardwareStatusCard.qml` | Status chips for Virtual Webcam (`/dev/video10`), Phone Mic (`desx_mic`), and Clipboard sync preview. |
| `PairedDevicesSheet.qml` | `components/PairedDevicesSheet.qml` | Trusted devices list with device ID, pairing date, 1-click Revoke action, and "Pair New Phone" button. |
| `PairingModal.qml` | `components/PairingModal.qml` | Pairing dialog featuring rendered QR code, endpoint details, 60-second countdown bar, and auto-dismiss upon phone connection. |
| `MConnectSettings.qml` | `MConnectSettings.qml` | Settings UI for DMS Settings Manager (toggles for showing phone name on bar and auto-hiding when offline). |

---

## 4. Control Center Integration Specification

DMS 2.1.0 uses standardized `ccWidget*` properties on `PluginComponent`:

```qml
PluginComponent {
    id: root

    // Tile metadata
    ccWidgetIcon: MConnectService.connected ? "smartphone" : "phonelink"
    ccWidgetPrimaryText: "MConnect"
    ccWidgetSecondaryText: MConnectService.connected ? (MConnectService.connectedDeviceName || "Connected") : "Ready"
    ccWidgetIsActive: MConnectService.connected
    ccWidgetIsToggle: false      // Clicking tile directly opens detail view
    ccDetailHeight: 520          // Drawer height in pixels

    // Detail Drawer view
    ccDetailContent: Component {
        ScrollView {
            anchors.fill: parent
            clip: false
            ScrollBar.horizontal.policy: ScrollBar.AlwaysOff
            ScrollBar.vertical.policy: ScrollBar.AlwaysOff

            Column {
                width: parent.width
                spacing: Theme.spacingM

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
  "description": "Desktop companion for MConnect: monitor phone connection, webcam, mic, clipboard sync, and instant QR pairing",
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
  "requires_dms": ">=2.0.0",
  "permissions": [
    "settings_read",
    "settings_write",
    "process"
  ],
  "license": "GPL-3.0"
}
```

### Upstream Registry Submission (`dux-plugin/afnan-mconnect.json`)

Formatted according to `duxlabs.dev/docs/contributing-registry`:

```json
{
  "name": "MConnect",
  "description": "Control deck companion for MConnect: real-time phone status, webcam, microphone, clipboard sync, and QR pairing",
  "author": "Afnan",
  "repo": "https://github.com/HyperAfnan/MConnect",
  "branch": "main",
  "subfolder": "dux-plugin",
  "version": "1.0.0",
  "type": "widget",
  "icon": "phonelink",
  "screenshot": "screenshot.png",
  "capabilities": ["dankbar-widget", "control-center"]
}
```

---

## 6. Installation & Hot-Reloading

### Manual Installation (Development)

Symlink the development directory directly into DMS plugin root:

```bash
mkdir -p ~/.config/dms/plugins
ln -sfn ~/Projects/bhang-bhosda/dux-plugin ~/.config/dms/plugins/mconnect
```

### Enable in DMS Configuration (`~/.config/dms/settings.json`)

1. **Top Bar (DankBar):** Add `"mconnect"` to `barConfigs[0].rightWidgets`:
   ```json
   {
     "id": "mconnect",
     "enabled": true
   }
   ```
2. **Control Center:** Add `"plugin_mconnect"` to `controlCenterWidgets`:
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
| Widget shows "Offline" / red dot | `mconnect.service` is not running | Run `systemctl --user start mconnect.service` |
| QR Code does not render in Pairing Modal | `dms` CLI or temporary file write permission missing | Verify `dms qr --help` works and `/tmp` is writable |
| Control Center tile does not appear | `plugin_mconnect` missing from `controlCenterWidgets` | Enable widget in DMS Control Center settings or add entry in `settings.json` |
| QML syntax error on reload | Optional chaining (`?.`) or invalid anchor inside Column | Check `journalctl --user -u dms -f` for parser line errors |

---

## 8. Verification

1. Start `mconnect.service` and observe `/run/user/1000/mconnect-state.json` generation.
2. Run `dms ipc call plugins reload mconnect`.
3. Open Control Center (`dms ipc call control-center open`): verify `MConnect` tile renders with phone icon.
4. Click tile: verify full detail drawer expands displaying Virtual Webcam, Mic, and Clipboard sync cards.
5. Connect test phone over Wi-Fi: verify title updates to connected model name (`realme RMX3868`) and status changes to `Connected`.
6. Click "Pair Phone": verify dynamic QR code generates and 60-second countdown starts.

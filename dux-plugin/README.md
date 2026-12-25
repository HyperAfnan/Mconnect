# MConnect Dux Modular Shell (DMS) Plugin

Desktop companion plugin for **MConnect** on [Dux Modular Shell](https://duxlabs.dev) (DMS / Quickshell on Wayland).

Integrates the background `mconnect` daemon and connected Android device directly into your desktop bar, dock, and control center.

---

## ✨ Features

- **DankBar Widget (Top Bar / Panel & Dock):**
  - Instant status pill (🟢 Connected, ⚪ Ready / Disconnected, 🟡 Pairing).
  - Displays connected phone model name (e.g. `realme RMX3868`).
  - Active hardware indicator badges (📷 Virtual Webcam streaming, 🎙️ Phone Microphone routed into PipeWire).
- **Popout Control Deck:**
  - Phone telemetry & IP connection address.
  - Peripheral statuses: V4L2 virtual camera node (`/dev/video10`), PipeWire mic stream (`desx_mic`), bidirectional clipboard sync state with preview of the last snippet.
  - Trusted devices manager with one-click revocation.
  - One-click daemon diagnostics & restart button.
- **Dynamic In-Shell QR Pairing:**
  - Generates a one-time cryptographic pairing token and renders a crisp QR code directly inside the shell modal for effortless phone camera scanning.
  - Automatically closes upon successful authentication.
- **Zero-Polling Performance:**
  - Interacts with `$XDG_RUNTIME_DIR/mconnect-state.json` via Linux `inotify` kernel events through `Quickshell.Io.FileView`.
  - Zero timer loops, zero unneeded polling, 0% idle CPU overhead.

---

## 🚀 Installation & Local Development

### Requirements
- **Dux Modular Shell:** `dms >= 2.0.0`
- **MConnect Linux Daemon:** `mconnect` (running as `systemd --user` service)

### 1. Symlink Plugin
Symlink this directory into your DMS plugins folder:
```bash
ln -sf "$(pwd)" ~/.config/dms/plugins/mconnect
```

### 2. Hot-Reload Plugin in DMS
Reload the plugin dynamically without restarting your shell or compositor:
```bash
dms ipc call plugins reload mconnect
```

### 3. Check Plugin Status
```bash
dms ipc call plugins status mconnect
dms ipc call plugins list
```

---

## 🛠️ Configuration
Open **DMS Settings → Plugins → MConnect** to configure:
- **Show Device Name in Bar:** Toggle between icon-only and full device name.
- **Hide When Disconnected:** Automatically hide the bar pill when no phone is active.

---

## 📄 License
GPL-3.0

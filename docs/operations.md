# Operations Guide

| | |
|---|---|
| **Audience** | Desktop operators, system administrators |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep + Arch Linux, 2026-12-28 |
| **Source of truth** | `packaging/mconnect.service`, `packaging/install.sh`, `linux/mconnect/src/main.rs`, `dux-plugin/` |

This guide covers deployment, lifecycle management, health checks, backup/restore, and recovery playbooks for MConnect across the Arch Linux desktop daemon, the Android mobile app, and the native Dux Modular Shell plugin.

---

## 1. Prerequisites

- **Desktop:** Arch Linux running Wayland (Niri, Hyprland, Sway, or GNOME/KDE) with `systemd --user` and `pipewire` / `pipewire-pulse`.
- **Shell (Optional but Recommended):** Dux Modular Shell (DMS 2.2.0+).
- **Kernel Drivers & Tools:** `v4l2loopback-dkms` (for virtual camera), `wl-clipboard` (for clipboard sync), `wireplumber`, `pactl`, `libnotify` (`notify-send`), `which`; optional `alsa-utils` (`amixer` fallback) and `niri` (Discord voice-state detection).
- **Phone:** Android 8.0+ (API 26+) connected to the same local Wi-Fi / LAN subnet.

---

## 2. Installing the Daemon (`mconnect`)

### Automatic Install via Script

```bash
cd /path/to/MConnect
./packaging/install.sh
```

This compiles the release binary with ThinLTO, installs it to `~/.local/bin/mconnect`, installs `~/.config/systemd/user/mconnect.service`, reloads systemd, and enables and starts `mconnect.service` so it starts automatically with `graphical-session.target` on login and reboot.

### Manual Installation

```bash
cd linux/mconnect
cargo build --release
install -m 755 target/release/mconnect ~/.local/bin/mconnect
install -m 644 ../../packaging/mconnect.service ~/.config/systemd/user/mconnect.service
systemctl --user daemon-reload
```

### Start & Enable Lingering

```bash
# Enable and start daemon user service
systemctl --user enable --now mconnect.service

# Enable lingering so daemon starts at boot and survives terminal exits
loginctl enable-linger "$USER"

# Verify active status
systemctl --user status mconnect.service
```

---

## 3. Installing the Dux Shell Plugin (`dux-plugin`)

Install **MConnect** from the Dux plugin registry when available; the manual steps below cover local development or a manual install.

### Link Plugin into DMS

```bash
mkdir -p ~/.config/dms/plugins
ln -sfn /path/to/MConnect/dux-plugin ~/.config/dms/plugins/mconnect
```

### Add to DMS Settings (`~/.config/dms/settings.json`)

To enable MConnect in the **Control Center**, ensure `plugin_mconnect` is added to `controlCenterWidgets`:

```json
{
  "id": "plugin_mconnect",
  "enabled": true,
  "w": 4,
  "h": 1
}
```

To display MConnect on the **Top Bar (DankBar)**, add `"mconnect"` to `barConfigs[0].rightWidgets`:

```json
{
  "id": "mconnect",
  "enabled": true
}
```

### Reload Plugin

```bash
dms ipc call plugins reload mconnect
```

---

## 4. Device Pairing Workflow

1. **Initiate Pairing from Desktop:**
   - **Via Control Center:** Open Control Center (`dms ipc call control-center open`), tap MConnect, and click **Pair Phone**.
   - **Via DankBar:** Click the MConnect pill on the top bar and click **Pair Phone**.
   - **Via Terminal:** Run `mconnect pair` to render an ASCII QR code directly in the terminal.
2. **Scan on Android Phone:**
   - Open MConnect on the phone.
   - Tap the camera QR button in the top bar (or open the drawer → **Pair new device**; manual JSON entry is available behind **Paste pairing JSON manually**).
3. **Automatic Connection:**
   - The phone validates the daemon ID, creates a device-bound ECDSA P-256 client certificate in Android Keystore, and connects over mandatory mutual TLS using the pinned daemon certificate fingerprint.
   - The desktop pairing dialog automatically closes upon successful authentication.

---

## 5. Health Checks & Verification

```bash
# 1. Daemon service health
systemctl --user status mconnect.service
journalctl --user -u mconnect -n 30 --no-pager

# 2. Network listener verification
ss -lntp '( sport = :8765 or sport = :8766 )'

# 3. mDNS service announcement
avahi-browse -rt _deck._tcp

# 4. Atomic runtime state verification
cat /run/user/$(id -u)/mconnect-state.json | jq .

# 5. Dux plugin IPC verification
dms ipc call plugins status mconnect
dms ipc call control-center openWith plugin_mconnect
```

---

## 6. Backup & State Restoration

To preserve device pairings across machine reinstalls, back up the configuration directory:

```bash
tar -czvf mconnect-backup.tar.gz ~/.config/deck/
```

Key state files in `~/.config/deck/`:
- `identity.json` (`0600`): Contains the daemon UUID and public hostname.
- `trusted_devices.toml` (`0600`): Stores authorized client device IDs and client-certificate SHA-256 fingerprints (no bearer tokens).
- `cert.pem` / `key.pem` (`0600`): Self-signed daemon TLS identity used for mutual-TLS connections.
- `config.toml`: Server port, bind address, and logging settings.

To restore, extract the archive to `~/.config/deck/` and restart `mconnect.service`.

---

## 7. Recovery Playbooks

### Graceful Shutdown Verification

`Ctrl-C` (`SIGINT`) or `systemctl --user stop mconnect.service` (`SIGTERM`) now tears down Discord capture before
background tasks are aborted: an active call recording is finalized with desktop sync disabled (segments kept under
`~/.local/state/mconnect/recordings/<session>/`), the phone microphone is stopped, the previously saved default
audio source is restored, `$XDG_RUNTIME_DIR/mconnect-pacat.pid` is removed, and the `ffmpeg`/`pacat` children are
killed and reaped instead of lingering as orphans. Verify with:

```bash
pactl get-default-source          # should be your physical/Bluetooth source again, not desx_mic
ls "$XDG_RUNTIME_DIR/mconnect-pacat.pid" 2>/dev/null || echo "pid file cleaned"
pgrep -af 'pacat|ffmpeg.*mconnect/recordings' || echo "no orphan capture children"
journalctl --user -u mconnect -n 20 --no-pager | grep -E "Discord capture|Recording stopped"
```

### Orphaned Virtual Microphone / PipeWire Source

Graceful stop/shutdown restores the default source and reaps the capture children. This playbook is only needed
after an abnormal crash (`kill -9`, power loss) or a failed restore:

```bash
pkill -9 -f 'pacat.*desx_mic'
pactl list short modules | grep desx_mic
pactl unload-module <module-id>
# Restore your real default microphone explicitly if it is still stuck:
pactl get-default-source
pactl set-default-source <your-source>
```

### Port 8765 Conflict

```bash
ss -lntp | grep 8765
# If occupied by another process, change port in ~/.config/deck/config.toml
nano ~/.config/deck/config.toml
systemctl --user restart mconnect.service
```

### Corrupted State File

If `mconnect-state.json` contains malformed data:

```bash
rm -f /run/user/$(id -u)/mconnect-state.json*
systemctl --user restart mconnect.service
```

### Reset All Pairings

```bash
mconnect devices --revoke all
# Or delete trusted devices file:
rm -f ~/.config/deck/trusted_devices.toml
systemctl --user restart mconnect.service
```

---

## 8. Uninstallation

```bash
# Stop and disable daemon service
systemctl --user disable --now mconnect.service
rm -f ~/.config/systemd/user/mconnect.service
rm -f ~/.local/bin/mconnect
systemctl --user daemon-reload

# Remove Dux plugin
rm -rf ~/.config/dms/plugins/mconnect
dms ipc call plugins reload mconnect

# Optional: remove all configuration and pairing keys
rm -rf ~/.config/deck ~/.local/state/mconnect/recordings
```

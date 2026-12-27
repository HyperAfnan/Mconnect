# Troubleshooting Playbook

| | |
|---|---|
| **Audience** | Desktop operators, support engineers |
| **Status** | Implemented & Live Verified |
| **Verified against** | v1.0.0 release prep + Arch Linux / Android 16 / DMS 2.2+, 2026-12-28 |
| **Source of truth** | This document; symptom-to-subsystem mappings across `docs/` |

When diagnosing MConnect issues, start by streaming live logs from both the desktop daemon and the Android client:

```bash
# Terminal 1: Arch Linux daemon journal
journalctl --user -u mconnect -f

# Terminal 2: Dux Modular Shell journal
journalctl --user -u dms -f

# Terminal 3: Android Logcat
adb logcat -s DeckConnection DeckService PhoneMicStreamer OggOpusStitcher DeckDiscovery
```

---

## 1. Discovery & Pairing Issues

### The phone finds no machines on the network

1. **Verify daemon listener:**
   ```bash
   systemctl --user status mconnect.service
   ss -lntp '( sport = :8765 or sport = :8766 )'
   ```
2. **Verify mDNS broadcast on Linux:**
   ```bash
   avahi-browse -rt _deck._tcp
   ```
3. **Subnet & AP Isolation:** Ensure both devices are on the same Wi-Fi SSID and that "AP Isolation" or "Client Isolation" is disabled in your router settings.
4. **Firewall:** Open ports 8765 (TCP), 8766 (TCP), and 5353 (UDP):
   ```bash
   sudo ufw allow 8765/tcp
   sudo ufw allow 8766/tcp
   sudo ufw allow 5353/udp
   ```

### Pairing token expired or rejected

- Pairing QR codes generated via `mconnect pair` or the Dux shell modal expire after **60 seconds**.
- If expired, click **Pair Phone** in the Dux shell popout or run `mconnect pair` again.
- If you see `UNAUTHORIZED` on reconnect, the client's token is not in `~/.config/deck/trusted_devices.toml`. Re-pair the device.

---

## 2. Dux Modular Shell & Control Center Issues

### MConnect tile does not appear in Control Center

1. Verify `dux-plugin` symlink:
   ```bash
   ls -la ~/.config/dms/plugins/mconnect
   ```
2. Verify `plugin_mconnect` is present and enabled in `~/.config/dms/settings.json` under `controlCenterWidgets`:
   ```json
   {
     "id": "plugin_mconnect",
     "enabled": true,
     "w": 4,
     "h": 1
   }
   ```
3. Restart DMS service:
   ```bash
   systemctl --user restart dms.service
   ```

### Widget displays "Offline" or red dot

1. Check if `mconnect-state.json` exists in your runtime dir:
   ```bash
   cat /run/user/$(id -u)/mconnect-state.json | jq .
   ```
2. If `running` is false or the file is missing, restart the daemon:
   ```bash
   systemctl --user restart mconnect.service
   ```

### QR Code in Pairing Modal fails to render

1. Verify `dms qr` is available in your shell:
   ```bash
   dms qr --help
   ```
2. Test generating a QR manually:
   ```bash
   dms qr "test" /tmp/test_qr.png && file /tmp/test_qr.png
   ```

---

## 3. Virtual Camera (`/dev/video10`)

### Linux daemon logs `/dev/video10 not found`

1. Check if the `v4l2loopback` kernel module is loaded:
   ```bash
   lsmod | grep v4l2loopback
   ```
2. Load the module with correct parameters:
   ```bash
   sudo modprobe v4l2loopback video_nr=10 card_label="MConnect Virtual Camera" exclusive_caps=1
   ```
3. Verify video device creation:
   ```bash
   v4l2-ctl --list-devices
   ```

### Applications (OBS, Discord, Zoom) show a black screen

1. Ensure the camera stream is actively toggled on via the Android app **Camera** tile.
2. Inspect daemon video socket logs:
   ```bash
   journalctl --user -u mconnect | grep -i camera
   ```
3. Test reading the raw device with `ffplay`:
   ```bash
   ffplay -f v4l2 -input_format mjpeg -video_size 1920x1080 -i /dev/video10
   ```

---

## 4. Clipboard Synchronization

### Text copied on desktop is not received by phone

1. Verify `wl-paste` is installed:
   ```bash
   which wl-paste wl-copy
   ```
2. Verify clipboard supervisor socket is active:
   ```bash
   ls -la /run/user/$(id -u)/mconnect-clipboard.sock
   ```
3. Ensure Android app is running with `DeckService` ongoing foreground notification visible. Android 10+ restricts background apps from reading the clipboard unless focused or granted foreground service privileges.

### Clipboard infinite loop

If text keeps echoing back and forth between devices:
1. Verify echo suppression SHA-256 hash caching in `linux/mconnect/src/actions/clipboard.rs`.
2. Restart the daemon to clear the session hash cache:
   ```bash
   systemctl --user restart mconnect.service
   ```

---

## 5. Phone Microphone & PipeWire Ingest

### Microphone cuts out when the phone screen turns off

1. Verify `DeckService` is running with `foregroundServiceType="connectedDevice|microphone"`:
   ```bash
   adb shell dumpsys activity services dev.desx.service.DeckService | grep -E "isForeground|foregroundServiceType"
   ```
2. Disable aggressive battery optimization for MConnect in Android App Info → Battery → **Unrestricted**.

### Crackling, distorted audio, or buffer under-runs

1. Verify PipeWire latency and sample rate with `pw-top`:
   ```bash
   pw-top
   ```
2. The jitter buffer dynamically bounds latency between 20ms and 150ms. If packet loss occurs, switch phone to 5GHz Wi-Fi.

---

## 6. Process Manager & Macro Deck

### Process kill command rejected

- `Refusing to terminate critical system component`: The target process is protected by safety guards in `actions/processes.rs` (e.g., `systemd`, `pipewire`, `wireplumber`, desktop compositors).
- If a regular termination fails, use force termination (sends `SIGKILL`).

---

## 7. Related Documentation

- [`operations.md`](./operations.md) — Standard operational workflows
- [`daemon.md`](./daemon.md) — Rust daemon internals and logging
- [`android-app.md`](./android-app.md) — Mobile client lifecycle and permissions
- [`dux-plugin.md`](./dux-plugin.md) — Dux Modular Shell plugin troubleshooting

# Virtual Camera (`actions/camera.rs`)

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented & Live Verified |
| **Verified against** | `bb72949`, 2026-12-26 |
| **Source of truth** | `linux/mconnect/src/actions/camera.rs`, `android/app/src/main/java/dev/desx/camera/{PhoneCameraStreamer,CameraStreamClient}.kt`, `android/app/src/main/java/dev/desx/connection/DeckConnectionManager.kt`, `android/app/src/main/java/dev/desx/ui/cards/CameraControlCard.kt` |

MConnect streams the Android phone's camera feed into a Linux virtual video device (`v4l2loopback`) over a dedicated
TLS-encrypted TCP connection on port `8766`. Desktop apps such as OBS Studio, Discord, Zoom, and Chromium can open the
virtual device (default `/dev/video10`) as a standard webcam.

---

## 1. Architecture & Pipeline

```mermaid
flowchart LR
    subgraph Phone["Android Phone"]
        Cam["CameraX"]
        Enc["MediaCodec H.264 (1920x1080 @ 30fps)"]
        NetTx["CameraStreamClient (TLS TCP :8766)"]
    end

    subgraph Desktop["Arch Linux Desktop (mconnect)"]
        NetRx["TLS TCP Ingest (:8766)"]
        FF["FFmpeg (-f h264 -> -pix_fmt yuyv422)"]
        V4L2["v4l2loopback (/dev/video10)"]
        Apps["Desktop Apps (OBS, Discord, WebRTC)"]
    end

    Cam --> Enc --> NetTx
    NetTx -->|Wi-Fi / LAN (TLS + session token)| NetRx
    NetRx --> FF --> V4L2 --> Apps
```

1. **Kernel Driver:** Requires `v4l2loopback` loaded with a dedicated card label (e.g.,
   `card_label="MConnect Virtual Camera"` and `exclusive_caps=1`).
2. **Dedicated Video Socket (`:8766`):** Accepts raw H.264 Annex B video separately from the main WebSocket control
   channel (`:8765`). Upgrades to TLS when `CAMERA_TLS_ACCEPTOR` is configured, verifies `is_trusted_peer_ip()`, and
   authenticates the connection with a 128-bit hex `session_token` compared in constant time.
3. **FFmpeg Transcode:** Spawns `ffmpeg` reading `-f h264 -fflags nobuffer -flags low_delay -i pipe:0` and writing raw
   uncompressed **`yuyv422`** frames (`-pix_fmt yuyv422 -f v4l2 <device>`). MJPEG ingest/encoding is not implemented.
4. **State Publishing:** Camera state (`active`, `device`, `resolution`, `fps`) is published atomically to
   `$XDG_RUNTIME_DIR/mconnect-state.json` and broadcast over WebSocket as `camera_state`.

---

## 2. Desktop Subsystem (`actions/camera.rs`)

- **Detection:** Checks `/dev/video10` first, then scans `/sys/class/video4linux/video*/name` for names containing
  `virtual` or `loopback`.
- **Defaults:** `DEFAULT_CAMERA_DEVICE = "/dev/video10"`, `DEFAULT_RESOLUTION = "1920x1080"`, `DEFAULT_FPS = 30`,
  `DEFAULT_CAMERA_PORT = 8766`.
- **Command Params:** `camera_start` reads optional `resolution`, `fps`, `port`, and `preferred_device` JSON fields
  (parameter validation is tracked in [#18](https://github.com/HyperAfnan/Mconnect/issues/18)).
- **Control Updates:** `camera_set_control` updates and broadcasts `lens`, `torch`, and `zoom_ratio`.
- **Auto-Cleanup:** If the client disconnects while streaming is active, `reconcile_client_disconnect()` aborts the
  listener task, kills the FFmpeg child process, clears `session_token`, and updates runtime state.

---

## 3. Android Implementation & Controls (`CameraControlCard.kt`)

- **Encoder (`PhoneCameraStreamer.kt`):** Captures via CameraX and encodes **H.264 (`MIMETYPE_VIDEO_AVC`)** using
  `MediaCodec`, defaulting to `1920x1080` at `30 fps`.
- **Hardcoded Request (`DeckConnectionManager.startCamera()`):** Sends `resolution = "1920x1080"`, `fps = 30`, and
  `port = 8766`.
- **Implemented UI Controls (`CameraControlCard.kt`):**
  - **Start / Stop Camera** button.
  - **Status Badge:** Shows `"LIVE (1080p30)"` when streaming, `"READY"` when `cameraState.isActive` on the daemon, and
    `"STANDBY"` otherwise.
  - **Lens Flip Button:** Switches between Back and Front cameras (shown while streaming).
  - **Torch Toggle Button:** Toggles rear LED fill light (shown while streaming).
  - **OLED Blackout Mode Button:** Opens `CameraBlackoutOverlay` to dim the screen while streaming.
  - **Zoom Slider:** Continuous `1.0x` to `4.0x` zoom control (shown while streaming).

### Not Yet Implemented (Planned Enhancements)

- Dynamic resolution selector (`1080p` / `720p` / `480p`).
- Configurable FPS cap selector (`30` / `60`).
- MJPEG encoder / input format option.
- Live bitrate and dropped-frame telemetry badge.
- Bracketed IPv6 endpoint parsing in `startCamera()` (tracked in [#6](https://github.com/HyperAfnan/Mconnect/issues/6)).

---

## 4. Kernel Module Configuration

`/etc/modprobe.d/v4l2loopback.conf`:
```ini
options v4l2loopback video_nr=10 card_label="MConnect Virtual Camera" exclusive_caps=1
```

Load module manually:
```bash
sudo modprobe v4l2loopback video_nr=10 card_label="MConnect Virtual Camera" exclusive_caps=1
```

Verify device existence:
```bash
v4l2-ctl --list-devices
```

---

## 5. Failure Modes

| Symptom | Cause | Solution |
|---|---|---|
| Daemon logs `/dev/video10 does not exist` | `v4l2loopback` module is not loaded | Run `sudo modprobe v4l2loopback video_nr=10 card_label="MConnect Virtual Camera" exclusive_caps=1` |
| Desktop app shows black screen | Device busy or missing `exclusive_caps=1` | Verify `exclusive_caps=1` in modprobe config and close competing apps |
| Stream fails after an unexpected probe/connect | Ingest listener exits on first bad connection | Restart camera stream from app (tracked in [#19](https://github.com/HyperAfnan/Mconnect/issues/19)) |
| High frame latency or stutter | Wi-Fi 2.4 GHz congestion | Switch phone and desktop to 5 GHz Wi-Fi or USB tethering |

---

## 6. Verification

1. Start camera streaming from the Android app `CameraControlCard` (or `mconnect toggle camera`).
2. Inspect daemon state:
   ```bash
   cat /run/user/$(id -u)/mconnect-state.json | jq .camera
   ```
3. Verify the `yuyv422` device stream on desktop using `ffplay`:
   ```bash
   ffplay -f v4l2 -input_format yuyv422 -video_size 1920x1080 -i /dev/video10
   ```
4. Confirm the Dux top bar / Control Center displays the active camera indicator.

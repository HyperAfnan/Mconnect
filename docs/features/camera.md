# Virtual Camera (`actions/camera.rs`)

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented & Live Verified |
| **Verified against** | `29bb5ce` + realme RMX3868 + Arch Linux `/dev/video10`, 2026-11-11 |
| **Source of truth** | `linux/mconnect/src/actions/camera.rs`, `android/app/src/main/java/dev/desx/ui/cards/CameraControlCard.kt` |

MConnect allows streaming the Android phone's camera feed directly into a Linux virtual video device (`v4l2loopback`) over the local network. Desktop applications like OBS Studio, Discord, Zoom, and Google Chrome can open the virtual camera as a standard hardware webcam (`/dev/video10`).

---

## 1. Architecture & Pipeline

```mermaid
flowchart LR
    subgraph Phone["Android Phone"]
        Cam["CameraX / Camera2"]
        Enc["JPEG / H.264 Encoder"]
        NetTx["TCP Video Stream (Port 8766)"]
    end

    subgraph Desktop["Arch Linux Desktop (mconnect)"]
        NetRx["TCP Stream Ingest"]
        V4L2["v4l2loopback Device (/dev/video10)"]
        Apps["Desktop Apps (OBS, Discord, WebRTC)"]
    end

    Cam --> Enc --> NetTx
    NetTx -->|Wi-Fi / LAN| NetRx
    NetRx --> V4L2
    V4L2 --> Apps
```

1. **Kernel Driver:** Requires the `v4l2loopback` kernel module loaded with a dedicated card label (e.g., `card_label="MConnect Virtual Camera"`).
2. **Dedicated Video Socket:** Port `8766` on the daemon accepts raw video stream frames independently from the main control WebSocket (port `8765`), ensuring telemetry and audio frames are never blocked by video buffers.
3. **State Publishing:** Camera state transitions (active, resolution, FPS) are published atomically to `$XDG_RUNTIME_DIR/mconnect-state.json` for live UI synchronization in the Dux shell plugin and Android cards.

---

## 2. Desktop Subsystem (`actions/camera.rs`)

`linux/mconnect/src/actions/camera.rs` manages the V4L2 virtual camera device and lifecycle:

- **Detection:** Probes `/sys/class/video4linux/video*/name` to automatically identify the `v4l2loopback` device associated with MConnect (default `/dev/video10`).
- **Configuration:** Writes video format metadata (`V4L2_PIX_FMT_YUYV` or `V4L2_PIX_FMT_MJPEG`), frame dimensions (e.g. `1920x1080`), and target framerate (30 FPS or 60 FPS).
- **Auto-Cleanup:** If the Android phone disconnects while camera streaming is active, `reconcile_client_disconnect()` automatically terminates the video ingest worker, releases `/dev/video10`, and updates the runtime state.

---

## 3. Android UI & Controls (`CameraControlCard.kt`)

The Android application provides dedicated controls inside `CameraControlCard.kt`:

- **Lens Selector:** Toggle between Back (Wide / Ultra-wide) and Front selfie camera.
- **Resolution Selector:** Dynamic resolution picker (1080p Full HD, 720p HD, 480p SD).
- **FPS Cap:** 30 FPS or 60 FPS streaming profile.
- **Flashlight / Torch:** Remote toggle for rear LED fill light during video calls.
- **Stream Status Badge:** Real-time indicator displaying active resolution, bitrate, and dropped frame telemetry.

---

## 4. Kernel Module Configuration

To ensure the virtual camera device is created at boot with correct permissions:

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
| Daemon logs `/dev/video10 not found` | `v4l2loopback` module is not loaded | Run `sudo modprobe v4l2loopback video_nr=10 ...` |
| Desktop app shows black screen | Device busy or opened in non-exclusive mode | Verify `exclusive_caps=1` is set in modprobe config |
| High frame latency or stutter | Wi-Fi 2.4 GHz congestion | Switch phone and desktop to 5 GHz Wi-Fi or USB tethering |

---

## 6. Verification

1. Start camera streaming from the Android app `CameraControlCard`.
2. Inspect daemon state:
   ```bash
   cat /run/user/1000/mconnect-state.json | jq .camera
   ```
3. Verify device stream on desktop using `ffplay`:
   ```bash
   ffplay -f v4l2 -input_format mjpeg -video_size 1920x1080 -i /dev/video10
   ```
4. Verify the top bar and Control Center MConnect widget displays the active camera badge (📷).

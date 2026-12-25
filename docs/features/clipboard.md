# Clipboard Synchronization (`actions/clipboard.rs`)

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented & Live Verified |
| **Verified against** | `29bb5ce` + Wayland/Niri + Android 14, 2026-11-11 |
| **Source of truth** | `linux/mconnect/src/actions/clipboard.rs`, `android/app/src/main/java/dev/desx/ui/cards/ClipboardControlCard.kt` |

MConnect provides bidirectional, low-latency clipboard synchronization between Arch Linux Wayland sessions and Android. Copying text on either device makes it instantly available on the other, guarded by cryptographic content hashing to eliminate infinite echo loops.

---

## 1. Architecture & Data Flow

```mermaid
sequenceDiagram
    participant Wayland as Wayland (wl-paste / wl-copy)
    participant Daemon as mconnect (clipboard supervisor)
    participant Android as Android (ClipboardManager)

    Note over Wayland,Android: Desktop -> Phone Copy
    Wayland->>Daemon: New selection via mconnect-clipboard.sock
    Daemon->>Daemon: Hash text (SHA-256) & check last_seen
    Daemon->>Android: WireMessage { event: "clipboard_sync", text: "..." }
    Android->>Android: Set primary clip & record hash

    Note over Wayland,Android: Phone -> Desktop Copy
    Android->>Daemon: WireMessage { action: "clipboard_set", text: "..." }
    Daemon->>Daemon: Hash text & record in echo suppression cache
    Daemon->>Wayland: wl-copy with text
```

---

## 2. Desktop Subsystem (`actions/clipboard.rs`)

### Wayland Clipboard Supervisor

1. **`wl-paste --watch` Integration:**
   - The daemon spawns and supervises a child process: `wl-paste --watch <mconnect-binary> clip-hook`.
   - On Wayland selection changes, `clip-hook` forwards the clipboard payload over a fast Unix Domain Socket: `/run/user/<uid>/mconnect-clipboard.sock`.
2. **Echo Suppression:**
   - Tracks the 64-bit FNV-1a / SHA-256 hash of the most recently injected text snippet.
   - If an incoming selection matches the last received phone payload, it is silently dropped to prevent ping-pong loops.
3. **Payload Truncation & Limits:**
   - Payloads larger than `config.clipboard.max_size_bytes` (default 256 KB) are ignored to protect memory and network bandwidth.
4. **Runtime State Publishing:**
   - Previews of the last copied text snippet (truncated to 64 chars) are published to `$XDG_RUNTIME_DIR/mconnect-state.json` for live display in the Dux shell plugin and Control Center.

---

## 3. Android Subsystem (`ClipboardControlCard.kt`)

- **Foreground Clipboard Listener:** Observes `ClipboardManager.OnPrimaryClipChangedListener` while the app or foreground service is running.
- **Background Synchronization:** When connected, background notifications allow 1-click clipboard paste to desktop.
- **Card UI (`ClipboardControlCard.kt`):**
  - Displays the last received clipboard snippet with timestamp.
  - Quick action buttons: **Push Local Clipboard** and **Pull Desktop Clipboard**.
  - One-click **Copy to Android Clipboard** button.

---

## 4. Configuration (`~/.config/deck/config.toml`)

```toml
[clipboard]
enabled = true
max_size_bytes = 262144      # 256 KB cap
sync_bidirectional = true
ignore_password_managers = true
```

---

## 5. Failure Modes

| Symptom | Cause | Solution |
|---|---|---|
| Desktop copy does not sync to phone | `wl-paste` binary missing on Arch Linux | Run `sudo pacman -S wl-clipboard` |
| Infinite copy loop | Echo suppression hash collision or disabled | Verify echo suppression logic in `clipboard.rs` |
| Android refuses clipboard access in background | Android 10+ background clipboard restrictions | Focus MConnect or trigger push via foreground service notification |

---

## 6. Verification

1. Copy text on Arch Linux desktop:
   ```bash
   echo "Hello from Linux" | wl-copy
   ```
2. Verify snippet in daemon state:
   ```bash
   cat /run/user/1000/mconnect-state.json | jq .last_clipboard_snippet
   ```
3. Verify Android app shows the updated snippet in `ClipboardControlCard`.
4. Tap "Push Local Clipboard" on Android: verify `wl-paste` on Linux prints the Android clipboard text.

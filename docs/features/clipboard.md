# Clipboard Synchronization (`actions/clipboard.rs`)

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented & Live Verified |
| **Verified against** | `8d0bfe8`, 2026-12-26 |
| **Source of truth** | `linux/mconnect/src/actions/clipboard.rs`, `linux/mconnect/src/config.rs`, `android/app/src/main/java/dev/desx/clipboard/ClipboardSyncManager.kt`, `android/app/src/main/java/dev/desx/ui/ControlScreen.kt`, `android/app/src/main/java/dev/desx/ui/SettingsScreen.kt` |

MConnect provides bidirectional, low-latency clipboard synchronization between Arch Linux Wayland sessions and Android.
Copying text on either device syncs it to the other, guarded by echo suppression hashes, sensitive MIME filtering, and
a `1 MiB` UTF-8 payload cap.

---

## 1. Architecture & Data Flow

```mermaid
sequenceDiagram
    participant Wayland as Wayland (wl-paste / wl-copy)
    participant Daemon as mconnect (clipboard supervisor)
    participant Android as Android (ClipboardSyncManager)

    Note over Wayland,Android: Desktop -> Phone Copy
    Wayland->>Daemon: New selection via mconnect-clipboard.sock
    Daemon->>Daemon: Hash text (DefaultHasher u64) & check echo cache
    Daemon->>Android: WireMessage event "clipboard_update" {text, timestamp, source}
    Android->>Android: Set primary clip & record hash (31 * h + ch)

    Note over Wayland,Android: Phone -> Desktop Copy
    Android->>Daemon: WireMessage command "clipboard_set" {text, timestamp}
    Daemon->>Daemon: Hash text & record 2000ms suppression window
    Daemon->>Wayland: wl-copy with text
```

---

## 2. Desktop Subsystem (`actions/clipboard.rs`)

### Wayland Clipboard Supervisor

1. **`wl-paste --watch` Integration:**
   - The daemon spawns and supervises `wl-paste --watch <mconnect-binary> clip-hook --max-bytes <N>`.
   - On Wayland selection changes, `clip-hook` inspects MIME types (with a `2s` timeout, skipping `passwordManagerHint`,
     `text/x-moz-password`, and `application/x-secret`), bounds stdin to `config.clipboard.max_size_bytes`, and forwards
     text over `$XDG_RUNTIME_DIR/mconnect-clipboard.sock` (mode `0600`).
   - The daemon short-circuits incoming hook payloads immediately when zero authenticated clients are connected so
     offline desktop copies are never stored in memory, persisted, or broadcast.
   - `wl-copy` / `xclip` writes are wrapped in a `2s` timeout that kills hung utilities cleanly.
2. **Echo Suppression:**
   - Desktop uses a single `u64` `std::collections::hash_map::DefaultHasher` (`last_set_hash` with a `2000 ms` suppression window
     plus `last_desktop_hash`) to drop reflected copies and prevent ping-pong loops.
3. **Payload Limits:**
   - Default `config.clipboard.max_size_bytes` is `1,048,576` bytes (`1 MiB`).
   - Incoming WebSocket frame/message limits derive from `max_size_bytes` (`1.25 MiB` default with `256 KiB` headroom,
     clamped to `[64 KiB, 4 MiB]`). Oversized `clipboard_set` payloads return `result.payload.success = false`.
4. **Runtime State Publishing:**
   - Previews of the last copied text snippet (truncated to **`80` characters**: first `77` chars + `"..."`) are
     published to `$XDG_RUNTIME_DIR/mconnect-state.json` for live display in the Dux shell plugin and Control Center.

---

## 3. Android Subsystem (`ClipboardSyncManager.kt`, `ControlScreen.kt` & `SettingsScreen.kt`)

- **Foreground Clipboard Listener:** Observes `ClipboardManager.OnPrimaryClipChangedListener` while the app is resumed.
- **Background Synchronization:** Foreground service notification actions provide 1-tap clipboard push when backgrounded.
- **Echo Suppression Hash:** Uses a lightweight rolling string hash (`h = 31 * h + s[i].code`) with a `3000 ms` monotonic
  TTL (`EchoHashTracker`) to ignore echoed updates without permanently suppressing legitimate re-copies.
- **Client-Side Size Guard:** Rejects payloads exceeding `1,048,576` UTF-8 bytes or `1,310,720` JSON-escaped wire bytes
  before transmitting.
- **v2 UI:** `ControlScreen` provides a **Clipboard** quick tile (push current clip) and a **Clipboard** card displaying the
  latest synced item with source/relative time and tap-to-copy. `SettingsScreen → Clipboard` holds **Clipboard sync**,
  **Skip sensitive content**, **Push**, and **Pull**.

---

## 4. Configuration (`~/.config/deck/config.toml`)

```toml
[clipboard]
enabled = true
filter_sensitive = true
max_size_bytes = 1048576     # 1 MiB default cap
```

---

## 5. Failure Modes

| Symptom | Cause | Solution |
|---|---|---|
| Desktop copy does not sync to phone | `wl-paste` binary missing on Arch Linux | Run `sudo pacman -S wl-clipboard` |
| Oversized clipboard rejected | Payload exceeds `1 MiB` UTF-8 or `1.25 MiB` wire cap | Copy smaller text or raise `clipboard.max_size_bytes` (up to `4 MiB` WS ceiling) |
| Android refuses clipboard access in background | Android 10+ background clipboard restrictions | Focus MConnect or trigger push via foreground service notification |
| `clipboard_get` returns structured `data` | Matches `protocol/v1.md` §12.1 (`result.payload.data.{text, timestamp}`) | Fallback to `result.message` kept for older daemons |

---

## 6. Verification

1. Copy text on Arch Linux desktop:
   ```bash
   echo "Hello from Linux" | wl-copy
   ```
2. Verify snippet in daemon state:
   ```bash
   cat /run/user/$(id -u)/mconnect-state.json | jq .last_clipboard_snippet
   ```
3. Verify Android app shows the updated snippet in the `ControlScreen` **Clipboard** card.
4. Tap **Push** in `Settings → Clipboard` (or the **Clipboard** tile on `ControlScreen`): verify `wl-paste` on Linux prints the Android clipboard text.

# Feature: Notification Sync & Individual App Filtering

## Overview

The Notification Sync feature enables an Android smartphone running **MConnect** to forward incoming application notifications to the Arch Linux desktop in real time. It integrates with the FreeDesktop notification specification (`org.freedesktop.Notifications`) over D-Bus, targeting notification managers such as **SwayNC** (SwayNotificationCenter), Dunst, Mako, GNOME, and KDE.

To prevent desktop distraction and notification spam, MConnect provides granular, per-application filtering, automatic suppression of sticky ongoing services (media playback, download meters, pedometers), rate-limited debouncing, and bidirectional interactive actions.

---

## Key Capabilities

1. **Per-App Individual Filtering (`AppNotificationsScreen`):**
   - Visual toggle switch for every application installed on the Android device (`System · Forwarded` / `Installed · Muted`).
   - Search bar to rapidly isolate and configure specific apps (e.g. WhatsApp, Slack, Discord, Telegram, Gmail).
2. **Background & Ongoing Alert Suppression:**
   - Filters out ongoing foreground service notifications (e.g. Spotify media controls, VPN status, weather persistent notifications, download bars) so they do not trigger desktop notification popups.
3. **Loopback & Self-Exclusion Protection:**
   - MConnect's own foreground notification (`dev.desx`) is strictly excluded to prevent recursive notification loops.
4. **Desktop Replaces-ID Updates:**
   - Uses `replaces_id` in D-Bus calls so that successive updates to an existing notification (e.g. new messages in a chat thread) update the existing desktop popup in-place without generating a barrage of duplicate toasts.
5. **Bidirectional Remote Actions:**
   - **Dismiss on Desktop → Dismiss on Phone:** Dismissing or swiping away a notification popup on SwayNC sends a `notification_dismiss` wire event back to Android, clearing the alert on the phone (`cancelNotification`).
   - **Dismiss on Phone → Close on Desktop:** Clearing or swiping away a notification on the phone dispatches `notification_remove`, closing the desktop popup via `CloseNotification`.
   - **"Mute App" Action on Desktop:** Clicking "Mute App" on a desktop notification persists the package into
     `[notifications].ignored_packages` in `config.toml` (via serialized atomic `Config::update_file()`), enforces it
     authoritatively on the daemon, and emits `notification_block_package` to Android.
   - **Supervised D-Bus Connection:** Reuses a single shared `zbus::Connection` across all notification calls and watches
     `org.freedesktop.DBus.NameOwnerChanged` for `org.freedesktop.Notifications` with `2s → 30s` backoff so restarts of
     `swaync` / `dms` automatically re-subscribe without restarting `mconnect`.
6. **Privacy Mode:**
   - Redacts `title` (`""`), `subtext` (`null`), and `body` (`"New notification"`) before transmitting over the wire, so
     desktop popups display only the app name and `"New notification"`.
7. **Input Caps & Debounce Hygiene:**
   - Android bounds `debounceCache` (`256` entries, pruning expired timestamps) and tracks forwarded keys (`512` cap) so
     `notification_remove` is only emitted for mirrored notifications.
   - Linux rejects empty or oversized `key` values (`> 512` bytes) and truncates `package_name` (`128`), `app_name`
     (`128`), `title` (`256`), `subtext` (`256`), and `body` (`2048`) on UTF-8 character boundaries.

---

## Desktop Configuration (`~/.config/deck/config.toml`)

Desktop-level defaults can be configured under the `[notifications]` section:

```toml
[notifications]
enabled = true
ignored_packages = ["dev.desx", "com.android.systemui"]
timeout_ms = 7000

[[notifications.context_rules]]
android_package = "com.whatsapp"
desktop_app_ids = ["zapfast"]
```

- `enabled`: Global toggle on the daemon side.
- `ignored_packages`: List of Android package names to silently ignore on the desktop.
- `timeout_ms`: Notification display duration in milliseconds (default: 7000).
- `context_rules`: Optional rules that suppress desktop popups when a matching desktop app window is currently open (leaving the notification untouched on the phone). On Niri, `mconnect` queries `$NIRI_SOCKET` on demand (zero polling) with a `/proc` executable basename fallback when the compositor socket is unavailable.

---

## Architecture

```
[Android Apps] ---> [DeckNotificationListenerService]
                           |
                     (Filter Checks: Master? Self? Ongoing? Blocked? Debounce?)
                           |
                     [DeckConnectionManager]
                           |
                      (WebSocket)
                           |
                     [Linux mconnect] ---> [D-Bus org.freedesktop.Notifications] ---> [SwayNC Popup]
                           |                                                            |
                     (Event Back) <----------------- [Action: Dismiss / Mute] <---------+
```

---

## Wire Protocol Reference

- `command` `notification_post`: Sent by Android when a permitted notification is posted or updated.
- `command` `notification_remove`: Sent by Android when a notification is cancelled on the phone.
- `event` `notification_dismiss`: Broadcasted by daemon when dismissed on desktop.
- `event` `notification_block_package`: Broadcasted by daemon when "Mute App" is invoked on desktop.

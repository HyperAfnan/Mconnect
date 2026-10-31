# Operations

| | |
|---|---|
| **Audience** | Operators |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `packaging/install.sh`, `packaging/deckd.service`, `linux/deckd/src/main.rs`, `AndroidManifest.xml` |

Install, run, upgrade, verify, and remove desx. Commands assume a normal Arch Linux user session.

## Prerequisites

- Arch Linux with `systemd --user` and `pipewire`/`pipewire-pulse`.
- A Rust toolchain (edition 2024) to build the daemon.
- JDK 17 and the Android SDK for the client.
- Optional: OBS Studio with the WebSocket server on port 4455; Niri for OBS window focus; `feh`/`zenity` for the tray
  QR viewer; `wl-copy` for the tray's copy action.

## Install the daemon

```bash
cd /path/to/desx
./packaging/install.sh
```

This builds the release binary, installs it to `~/.local/bin/deckd`, installs `~/.config/systemd/user/deckd.service`,
and runs `systemctl --user daemon-reload`.

Manual equivalent:

```bash
cd linux/deckd && cargo build --release
install -m 755 target/release/deckd ~/.local/bin/deckd
install -m 644 ../../packaging/deckd.service ~/.config/systemd/user/deckd.service
systemctl --user daemon-reload
```

## Start and keep running

```bash
systemctl --user enable --now deckd
loginctl enable-linger "$USER"     # start at boot and survive logout
systemctl --user status deckd
```

The unit uses `Restart=always`, `RestartSec=2`, and `StartLimitIntervalSec=0`, so systemd keeps retrying.

## Pair the phone

1. On the desktop: `deckd pair` (terminal QR) or use the tray's **Pair New Device**.
2. On the phone: install the APK, open the app, **Scan Terminal QR** (camera) or paste the JSON manually.
3. The phone stores the token and connects automatically.

Pairing tokens expire after 60 seconds.

## Install the Android app

```bash
cd android
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

First launch requests camera access (when opening the pairing screen) and, on first connect, notification permission.
The phone mic requests `RECORD_AUDIO` on first use.

## Verification checklist

```bash
systemctl --user status deckd
journalctl --user -u deckd -n 50 --no-pager
ss -lntp | grep 8765
avahi-browse -rt _deck._tcp
~/.local/bin/deckd status
```

Expected: service active, port listening, mDNS service visible, phone listed as paired, deck showing **Deck Active**.

## Upgrade

```bash
git pull
./packaging/install.sh
systemctl --user restart deckd
```

Rebuild and reinstall the APK for client changes. The pairing survives daemon upgrades because identity and trusted
devices are files under `~/.config/deck`.

## Logs and health

```bash
journalctl --user -u deckd -f
journalctl --user -u deckd -b --no-pager | tail -200
journalctl --user -u deckd | grep -E "ERROR|WARN"

# Audio health
pactl list short sources
pactl list short sinks
pw-top
```

## Backup and restore

State that matters:

```
~/.config/deck/identity.json
~/.config/deck/trusted_devices.toml
~/.config/deck/config.toml
```

Back these up to keep pairings across reinstalls. Restoring `identity.json` under a different hostname is fine; the
`daemon_id` is what the phone stores.

## Recovery playbooks

**Orphaned virtual microphone**

```bash
pkill -9 -f 'pacat.*desx_mic'
pactl list short modules | grep desx_mic
pactl unload-module <id>
```

**Orphaned recording process**

```bash
pgrep -af 'ffmpeg.*desx_recordings'
pkill -f 'ffmpeg.*desx_recordings'
```

**Port conflict**

```bash
ss -lntp | grep 8765
systemctl --user status deckd
```

Change `server.port` in `~/.config/deck/config.toml` and restart, or stop the conflicting process.

**Tray missing**

```bash
echo "$WAYLAND_DISPLAY $DISPLAY"
journalctl --user -u deckd | grep -i tray
```

The tray is skipped when no graphical session is detected.

**Daemon won't start**

```bash
~/.local/bin/deckd check
journalctl --user -u deckd -n 100 --no-pager
```

A corrupt `config.toml` surfaces as a TOML parse error; a malformed `identity.json` surfaces as a JSON parse error.
Both files can be moved aside to regenerate defaults (losing pairings for the identity file).

## Android recovery

- **Re-pair after uninstall:** uninstalling clears the encrypted pairing. Run `deckd pair` again.
- **Stuck on Discovery:** confirm the same Wi-Fi/VLAN, mDNS is not blocked, and the daemon is running.
- **Mic silent in background:** confirm the persistent notification is present; without the foreground service Android
  mutes background capture.

## Uninstall

```bash
systemctl --user disable --now deckd
rm -f ~/.config/systemd/user/deckd.service
rm -f ~/.local/bin/deckd
systemctl --user daemon-reload

# Optional: remove all daemon state (pairings, identity, config)
rm -rf ~/.config/deck /tmp/desx_recordings
```

Uninstalling the Android app removes its encrypted pairing and preferences.

## Related

- [`daemon.md`](./daemon.md)
- [`troubleshooting.md`](./troubleshooting.md)
- [`security.md`](./security.md)
- [`../packaging/install.sh`](../packaging/install.sh)

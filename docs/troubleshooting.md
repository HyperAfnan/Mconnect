# Troubleshooting

| | |
|---|---|
| **Audience** | Operators |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | This page; symptom-to-code mappings reference the subsystem pages |

Symptom → likely cause → diagnostic command → fix. Start every investigation with the daemon journal and logcat:

```bash
journalctl --user -u deckd -f
adb logcat -s DeckConnection DeckService PhoneMicStreamer OggOpusStitcher DeckDiscovery
```

---

## Discovery and pairing

### The phone finds no machines

1. Is the daemon running and listening?
   ```bash
   systemctl --user status deckd
   ss -lntp | grep 8765
   ```
2. Is mDNS visible on the network?
   ```bash
   avahi-browse -rt _deck._tcp
   ```
3. Are both devices on the same subnet/VLAN? Guest Wi-Fi and client isolation block mDNS.
4. Toggle Wi-Fi on the phone, or press Refresh in the app. The discovery list is not cleared on stop, so restart the
   app if entries are stale.

### Pairing is rejected or expired

- QR tokens live 60 seconds. Re-run `deckd pair` or the tray's **Pair New Device**.
- `TOKEN_EXPIRED` after a successful scan usually means the token was already consumed.
- `UNAUTHORIZED` on reconnect means the stored token does not match `trusted_devices.toml`; re-pair or check whether
  the daemon was reinstalled with a fresh `~/.config/deck`.
- The app can show a **PAIRED** badge for a pairing that was never approved. If authentication then fails, re-pair.

### Connect loop / stuck on "Reconnecting"

- `journalctl` shows a connection opening and closing immediately: inspect for `auth_error` or version mismatch.
- The client retries at 1 s if the socket opens but `welcome` never arrives. Confirm the phone and daemon run the same
  protocol version.
- Every second retry dials `127.0.0.1:8765` as a legacy fallback; that attempt always fails on a normal LAN. Expect one
  extra delay.

---

## Microphone

### Mic is silent when the app is in the background

The phone needs the foreground service. Check:

```bash
adb shell dumpsys activity services dev.desx | grep -i deck
adb shell dumpsys power | grep -i desx
```

If no service/notification is present, the session did not start the service (or the OS refused). Reconnect from the
app and accept the notification permission.

### Mic stays on after Disconnect or after leaving a VC

1. Check the phone privacy indicator and `adb shell dumpsys media.audio_flinger | grep -i record`.
2. On the desktop:
   ```bash
   pactl list short sources | grep desx_mic
   ```
3. If the daemon still reports `desx_mic`, stop it explicitly:
   ```bash
   # From the app: toggle Phone Mic off, or disconnect.
   # Last resort:
   pkill -9 -f 'pacat.*desx_mic'
   pactl list short modules | grep desx_mic   # unload each id
   ```
4. Leaving a VC should stop both recording and mic after a 10-second grace. If it does not, check
   `journalctl | grep "VC absent past grace period"`.

### Desktop hears silence

```bash
pactl get-default-source        # should be desx_mic while the phone mic is on
pactl list short sources | grep desx
pactl list short sinks | grep desx
```

Then verify the app is actually sending: daemon log lines `Decoded Opus phone mic frame` with non-zero `rms`.

### Robotic, stuttering, or dropping audio

- Check Wi-Fi quality and distance; the stream is ~48 kbps over a persistent socket.
- Watch buffer depth: `journalctl ... | grep queued_chunks`. Repeated near-zero values mean starvation.
- Check CPU: `pw-top`, `top -p $(pidof deckd)`.
- If the phone was backgrounded without the foreground service, audio is muted by the OS.

### Loud noise burst on the desktop

This was a bug where an undecodable Opus frame was replayed as PCM. It is fixed: the daemon now logs
`Dropping undecodable Opus frame; inserting concealment silence` and pushes silence. If you still hear a burst, capture
the journal around the event and report it.

### Mic isn't in the application's input list

- `pactl list short sources` must contain `desx_mic`.
- Restart the app/daemon after toggling; some apps cache device lists.
- Confirm the remap source was created (`journalctl | grep desx_mic`).

---

## Recording

### No recording card during a call

Discord must have an active `recStream` source output:

```bash
pactl list source-outputs | grep -A4 -i discord
```

A corked stream or a renamed media stream means detection fails.

### Recording is silent

- Is the default sink muted? `pactl get-sink-mute @DEFAULT_SINK@`.
- Check the journal for the ffmpeg command: it should reference `@DEFAULT_SINK@.monitor` and conditionally `desx_mic`.
- If the phone mic is off, only desktop audio is captured; that is expected.

### File missing on the phone

- logcat `OggOpusStitcher` for the stitch error.
- Confirm the chunks arrived: logcat `Saved recording chunk`.
- Check free space and MediaStore access: `adb shell ls -l /sdcard/Recordings/desx/`.
- Segments left on the desktop: `ls /tmp/desx_recordings`.

### Recording keeps running after leaving the VC

Expected behaviour is automatic stop after 10 seconds. If it persists, check the daemon version and the journal for the
reconciliation warning. Stop manually with the card or `discord_record_stop`.

---

## OBS

| Symptom | Fix |
|---|---|
| Card absent | Start OBS; `pgrep -x obs` |
| No scenes | Enable OBS → Tools → WebSocket Server Settings (port 4455) |
| Identify rejected | OBS has a password; the client does not support auth — disable it |
| Focus button no-op | The feature is Niri-only |
| Telemetry stutter | The daemon reconnects to OBS every 3 s; expected cost |

---

## Process manager

- `Refusing to terminate critical system component`: the process is in the protected list.
- `kill failed`: the process may have exited, or it belongs to another user. Try `force` only if necessary.
- Empty list: no process exceeds the 20 MB reporting threshold.

---

## Audio routing

- Card shows "Connected" but output stays on speakers: `pactl get-default-sink` and journal `Failed to auto-route`.
- Headphones not detected: the card must expose a headphone port with `available` in `pactl list sinks`.
- Auto-routing overrides a manual choice every 5 seconds by design; toggle it off.

---

## Service, tray, and ports

```bash
systemctl --user status deckd
journalctl --user -u deckd -n 100 --no-pager
ss -lntp | grep 8765
```

- `Address already in use`: another process holds 8765; change the port or stop it.
- Tray missing: no graphical session, or no StatusNotifierItem host.
- After `deckd devices --revoke`, restart the daemon for the change to take effect.

---

## Related

- [`operations.md`](./operations.md)
- [`audio.md`](./audio.md)
- [`connectivity.md`](./connectivity.md)
- [`features/discord-recording.md`](./features/discord-recording.md)

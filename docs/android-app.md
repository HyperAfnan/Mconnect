# Android App

| | |
|---|---|
| **Audience** | Contributors |
| **Status** | Implemented |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `android/app/src/main/java/dev/desx/`, `AndroidManifest.xml`, `app/build.gradle.kts` |

A single-Activity Kotlin/Jetpack Compose app. It discovers the desktop, pairs once, keeps a WebSocket session alive
from an application-scoped object, and runs a foreground service so the connection and microphone survive
backgrounding.

## Module map

| Package | Responsibility |
|---|---|
| `dev.desx` | `MainActivity` (navigation + Compose host), `DesxApp` (application) |
| `dev.desx.session` | `DeckSession` — app-scoped owner of pairing, layout, connection, audio |
| `dev.desx.service` | `DeckService` — foreground anchor, wake lock, notification |
| `dev.desx.connection` | `DeckConnectionManager` — WebSocket, handshake, commands, events, chunks |
| `dev.desx.audio` | `PhoneMicStreamer`, `OpusEncoderWrapper`, `OggOpusStitcher` |
| `dev.desx.discovery` | `DeckDiscoveryService` — NSD + multicast lock |
| `dev.desx.pairing` | `PairingManager`, `QrPayload` |
| `dev.desx.model` | Wire models, `DeckTile`, `DeckLayoutManager`, `DiscoveredDeck` |
| `dev.desx.ui` | Screens, dashboard cards, theme |

## Navigation

```mermaid
stateDiagram-v2
    [*] --> DISCOVERY
    DISCOVERY --> PAIRING: scan QR
    PAIRING --> CONTROL_DECK: welcome received
    DISCOVERY --> CONTROL_DECK: connect to paired deck
    CONTROL_DECK --> DISCOVERY: Disconnect
    CONTROL_DECK --> DISCOVERY: AUTH_FAILED
```

- `DISCOVERY` — mDNS results, paired/unpaired badges, connect or scan.
- `PAIRING` — CameraX QR scanner with manual JSON paste fallback.
- `CONTROL_DECK` — audio routing card, optional Discord and OBS cards, tile grid, RAM badge.

The current screen is held in Compose `remember`, so a configuration change returns to Discovery briefly and relies on
the persisted connection status to bounce back to the deck. See [`limitations.md`](./limitations.md).

## Session ownership

```mermaid
flowchart TD
    App["DesxApp : Application"] --> Session["DeckSession"]
    Session --> PM["PairingManager"]
    Session --> LM["DeckLayoutManager"]
    Session --> CM["DeckConnectionManager"]
    CM --> MS["PhoneMicStreamer"]
    Session --> FGS["DeckService"]
```

- `DeckSession` is created in `DesxApp.onCreate` and lives for the process.
- `MainActivity` only holds a reference; it never constructs or tears down the managers.
- `MainActivity.onDestroy` intentionally does **not** disconnect.
- `DeckSession.connect` starts `DeckService`; `disconnect` stops it.
- Rotation therefore preserves the socket and the microphone state.

## Foreground service

- Declared with `foregroundServiceType="connectedDevice|microphone"`, `exported=false`, `stopWithTask=false`.
- Actions: `START`, `MIC_ON`, `MIC_OFF`, `DISCONNECT`.
- `START` promotes the service with the `connectedDevice` type and an ongoing low-importance notification.
- `MIC_ON` promotes to `connectedDevice|microphone` **before** sending the start command; if the OS refuses the mic
  type, capture is not started.
- Holds a `PARTIAL_WAKE_LOCK` for the session so Doze does not freeze the socket.
- `onTaskRemoved` stops the microphone but keeps the connection and notification alive.
- `START_NOT_STICKY`: if the process dies there is no session to restore.

## Permissions

| Permission | Requested when | Failure behaviour |
|---|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | Install | App cannot connect |
| `CHANGE_WIFI_MULTICAST_STATE` | Discovery start | mDNS may miss broadcasts |
| `CAMERA` | Opening the pairing screen | Manual paste fallback remains |
| `RECORD_AUDIO` | First phone-mic attempt | Mic start is refused with a Toast; no daemon command is sent |
| `POST_NOTIFICATIONS` | First connect (API 33+) | FGS still runs; notification may be hidden |
| `WAKE_LOCK` | Install | Service holds the lock while alive |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `FOREGROUND_SERVICE_MICROPHONE` | Install | Required for the FGS types on API 34 |

Manifest notes: `usesCleartextTraffic="true"` (plaintext `ws://`), `allowBackup="true"`, and the Activity adds
`FLAG_KEEP_SCREEN_ON`.

## Connection behaviour

- OkHttp WebSocket; ping every 10 s, connect timeout 5 s.
- Reconnect backoff: 1, 2, 4, 8, 15, 30 seconds (capped).
- Listener callbacks are guarded by socket identity so an obsolete socket cannot tear down the live one.
- Commands are correlated by id with a 10 s timeout; all pending callbacks fail on disconnect.
- Recording chunks are decoded and written on `Dispatchers.IO` behind a mutex, then acked to the daemon.
- The Daemon's `discord_vc_state` is mirrored defensively: local capture is released when the daemon reports the mic
  off, and a 10 s absent-VC fallback sends explicit stop commands.

## UI inventory

| Composable | Shown when | Purpose |
|---|---|---|
| `BluetoothAudioCard` | Always | Output routing status, auto-route toggle, Route Now |
| `DiscordVcCard` | `in_vc || is_recording || is_mic_active` | Record, mic toggle, VU meter, DSP tuning |
| `ObsStudioCard` | `obs.is_running` | Record, virtual cam, scenes, sources, focus |
| `DeckTileGrid` | Always | Two-column grid of six default macros |
| `SystemMetricsSheet` | RAM badge tapped | Top processes, kill action |

## Build and install

```bash
cd android
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`compileSdk`/`targetSdk` 34, `minSdk` 26, JDK 17. Gradle and AGP versions live in
[`gradle/libs.versions.toml`](../android/gradle/libs.versions.toml) and the wrapper.

## Failure modes

| Symptom | Cause | Where |
|---|---|---|
| Mic goes silent in background | FGS not running / OS refused the mic type | `adb shell dumpsys activity services dev.desx`, logcat `DeckService` |
| Mic stays on after Disconnect | Regression: `disconnect()` must stop the streamer | `DeckConnectionManager.disconnect` |
| "Not connected to daemon" | Socket dropped between taps | UI Toast from `micError` |
| Pairing shows PAIRED but auth fails | Token persisted before approval | `PairingManager.savePairing` |
| Recording file missing | Stitch failed or MediaStore error | logcat `OggOpusStitcher` |
| Deck drops on rotation | Should not happen; session is app-scoped | `DesxApp.session` wiring |

## Related

- [`architecture.md`](./architecture.md)
- [`audio.md`](./audio.md)
- [`connectivity.md`](./connectivity.md)
- [`security.md`](./security.md)

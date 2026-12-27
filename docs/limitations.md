# Known Limitations

| | |
|---|---|
| **Audience** | Everyone |
| **Status** | Current (synced against open GitHub issues) |
| **Verified against** | v1.0.0 release prep, 2026-12-28 |
| **Source of truth** | Open issues on [`HyperAfnan/Mconnect`](https://github.com/HyperAfnan/Mconnect/issues), `linux/mconnect/`, `android/`, `dux-plugin/` |

Current gaps, stated plainly. Each item summarizes the user-visible effect, workaround, and tracking issue where one exists.

## Platform & Installation

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| Linux daemon targets Arch Linux x86_64 only | No Fedora/Debian/ARM packages yet (`pipewire`, `ffmpeg`, `v4l2loopback` expected) | Build from source on Arch or adapt `packaging/` for other distros | — |
| No standalone Linux GUI | Desktop UI requires the Dux Modular Shell plugin; non-DMS users are CLI-only | Use `mconnect` CLI, `mconnect pair`, and `mconnect-state.json` | [#100](https://github.com/HyperAfnan/Mconnect/issues/100) |
| Dux plugin requires DMS `>= 2.2.0` | Older DMS versions cannot load the plugin | Upgrade Dux Modular Shell | — |
| Protocol v2 requires re-pairing from v1 clients | Legacy token-only `trusted_devices.toml` entries are dropped on load | Re-pair the phone via `mconnect pair` | — |

## Security & Transport

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| Default bind is `0.0.0.0` | Reachable on all local interfaces (non-private peers are dropped by `is_trusted_peer_ip()` when `server.allow_only_private_network = true`) | Set `server.bind_address` or restrict ports `8765`/`8766` via firewall | — |
| OBS control is only available via the protocol/CLI | The v2 Android UI has no OBS card (legacy `ObsStudioCard` is unused); DMS does not expose OBS controls | Drive OBS through the wire protocol / CLI commands documented in [`features/obs-studio.md`](./features/obs-studio.md) | — |

## Camera, Audio & Recording

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| Camera start parameters are hardcoded in the Android app | The daemon accepts `resolution`/`fps`, but `DeckConnectionManager.startCamera()` always requests `1920x1080` @ `30fps` and there is no UI selector | None yet; camera runs at the default | — |
| Virtual camera needs `ffmpeg` + `v4l2loopback-dkms` | Camera tile fails without those packages and a loaded `v4l2loopback` card (`/dev/video10` default) | Install both packages and load the module | — |
| Phone -> PC audio requires Android 10+ (API 29) and per-session `MediaProjection` consent | Each session needs user approval for audio capture; DRM apps (`ALLOW_CAPTURE_BY_NONE`) output silence | Approve the projection banner per session | — |
| Discord VC detection uses `niri msg windows` | Automatic VC detection only works on Niri; other compositors cannot detect Discord voice windows | Install `niri` or start/stop recording through the CLI/tile manually | — |
| Hardware audio test (`test_phone_mic_lifecycle`) ignored by default | Requires a live PipeWire session | Run explicitly with `--ignored` on the desktop | — |
| Crash/power-loss recovery for the virtual mic is manual | `kill -9` or power loss can leave `desx_mic` behind | Follow the orphaned virtual microphone playbook in [`operations.md`](./operations.md) | — |

## Wireless ADB, Screen Share & Developer Mode

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| `WRITE_SECURE_SETTINGS` must be granted manually | Remote Wireless Debugging toggles and temporary developer mode are unavailable until granted | One-time `adb shell pm grant dev.desx android.permission.WRITE_SECURE_SETTINGS` | — |
| Realme/OPPO/OnePlus "Disable permission monitoring" cannot be written by apps | Temporary developer mode may drop the `WRITE_SECURE_SETTINGS` grant when developer options are toggled off; the setting is shown read-only | Toggle "Disable permission monitoring" manually in Developer options | — |

## Android UI, Notifications, Clipboard & Updates

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| Attention-based notification suppression and routing is not implemented | Notifications are filtered per app only (allow/block list, privacy mode) | Use per-app filters in `AppNotificationsScreen` | [#95](https://github.com/HyperAfnan/Mconnect/issues/95) |
| In-app updater is Android-only | Linux users update via AUR/package manager; there are no desktop update notifications | Update `mconnect-bin` or reinstall the release tarball | — |
| In-app updates require "Install unknown apps" permission and a user confirmation | Android cannot silently install an APK without Device Owner privileges; the APK is SHA-256 verified before the system installer opens | Enable the permission once, or install manually from GitHub Releases | — |
| `Request a feature` screen is a local UI placeholder | It does not submit anything | Open a GitHub issue instead | — |

## Related

- [`security.md`](./security.md)
- [`connectivity.md`](./connectivity.md)
- [`troubleshooting.md`](./troubleshooting.md)
- [`testing.md`](./testing.md)

# Known Limitations

| | |
|---|---|
| **Audience** | Everyone |
| **Status** | Current (synced against open GitHub issues) |
| **Verified against** | `bb72949`, 2026-12-26 |
| **Source of truth** | Open issues on [`HyperAfnan/Mconnect`](https://github.com/HyperAfnan/Mconnect/issues) |

Current gaps, stated plainly. Each item summarizes the user-visible effect, workaround, and tracking issue.

> **Resolved since the previous revision:** Plaintext-only default transport, missing desktop pairing approval,
> world-readable `trusted_devices.toml`, restart-required revocation, `127.0.0.1` reconnect retries, `allowBackup="true"`,
> missing `LICENSE`, missing CI pipeline (`.github/workflows/ci.yml` and `release.yml` exist), tracked `app-debug.apk`,
> missing release signing/R8 minification (`#56`, local `bb72949`), missing `uninstall.sh` (`#57`, local `bb72949`), zero
> Android unit tests (`#58`, 8 test suites now), clipboard `>16 KB` WS drops (`#1`), `discord_chunk_ack` path traversal
> (`#17`), exported widget `TOGGLE_*` actions (`#48`), Dux plugin CLI error handling/bar parity (`#49`–`#53`, `#88`), and
> wireless ADB spaced mDNS parsing (`#92`), fail-closed TLS startup (`#8`), malformed unauthenticated JSON/`hello`/
> `pair_request` `auth_error` + rate limiting (`#3`), closing sockets on `PAIRING_DENIED` (`#10`), auth-gated `event_tx`
> subscription (`#37`), separate unexported `WidgetActionReceiver` (`#86`), unauthenticated `ping` rejection &
> `10s` handshake timeout (`#9`), atomic `trusted_devices.toml` writes & safe revocation `mtime` tracking (`#11`),
> control-socket JSON error reply & `5s` read timeout (`#13`), `--config` directory derivation (`#4`), session-keyed
> multi-client runtime state & last-client teardown (`#5`), clearing `last_clipboard_snippet` when disconnected (`#14`),
> UDP discovery respecting `server.bind_address` (`#7`), `mconnect-<host>` CN + 10-year TLS cert validity (`#16`),
> structured `clipboard_get` `result.payload.data` (`#2`), IPv6-safe `DiscoveredDeck.extractHost()` (`#6`),
> `AtomicReference` TLS pinning state (`#12`), RFC 6455 Ping/Pong keepalive standardization (`#81`), private `0700`
> `$XDG_STATE_HOME/mconnect/recordings` dir + UUID-suffixed session IDs (`#23`), non-rebroadcasting chunk tracking + safe
> `OggOpusStitcher` fallback retention (`#28`), SHA-256 verified `discord_chunk_ack` (`#85`), async `tokio::process::Command`
> and bounded `pacat` stdin writes in `discord.rs` (`#22`), dynamic ALSA card/mic recovery without hardcoded PCI IDs
> (`#26`), owned `pacat` PID tracking + mono virtual mic alignment (`#27`), and `audio_router.rs` verified port switches,
> subscriber-gated polling, scoped `Ports:` parsing, and persisted `[audio_router].enabled` (`#29`), Mutex-serialized
> `PhoneMicStreamer` lifecycle + generation-guarded source switching (`#20`), async `MediaCodec.Callback`
> `OpusEncoderWrapper` fixing `INFO_OUTPUT_FORMAT_CHANGED` frame shifts (`#21`, `#83`), and `PhoneMicStreamer` dead code
> removal + supervised/cancelled `TileService` coroutine scopes (`#34`).

---

## Security & Transport

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| Default bind is `0.0.0.0` | Reachable on all local interfaces (filtered by `is_trusted_peer_ip()`) | Set `server.bind_address` or restrict ports `8765`/`8766` via firewall | — |
| One-way TLS + static bearer token | Not yet upgraded to mutual TLS (mTLS) | Use on trusted networks; revoke unused devices | [#78](https://github.com/HyperAfnan/Mconnect/issues/78) |
| `EncryptedSharedPreferences` deprecated | Planned migration to Jetpack DataStore + Google Tink | None required today | [#77](https://github.com/HyperAfnan/Mconnect/issues/77) |

## Daemon, CLI & Multi-Client

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| `send_clip_hook` unbounded & clipboard broadcasts with 0 clients | Unnecessary hook traffic when offline | Stop `wl-paste` watcher if unused | [#43](https://github.com/HyperAfnan/Mconnect/issues/43) |

## Camera, Audio & Recording

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| Camera codec/resolution/FPS hardcoded to H.264 `1920x1080` @ `30fps` | No UI selector for `720p`/`480p`, `60fps`, or MJPEG | Use 5 GHz Wi-Fi or USB tethering for bandwidth | — |
| Unvalidated `preferred_device`, `fps`, and `port` in `camera_start` | Invalid values fail in FFmpeg or bind calls | Use defaults from Android app | [#18](https://github.com/HyperAfnan/Mconnect/issues/18) |
| Camera ingest listener exits on first bad connection & broadcasts `session_token` | Failed probe requires restarting camera stream | Restart camera from app | [#19](https://github.com/HyperAfnan/Mconnect/issues/19) |
| `PhoneCameraStreamer.stopStreaming()` races | Lens switch drops custom res; rare race on rapid toggle | Re-toggle camera if it fails to restart | [#30](https://github.com/HyperAfnan/Mconnect/issues/30) |
| `audio_router` still uses `pactl` polling when a client is connected | Periodic subprocess spawns while connected (PipeWire native migration planned) | Disable auto-routing if unused | [#82](https://github.com/HyperAfnan/Mconnect/issues/82) |

## Wireless ADB & Screen Sharing

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| TOCTOU race in `screen_share::start_for_peer()` | Rapid double-start can spawn two `scrcpy` processes | Wait for state transition before tapping again | [#24](https://github.com/HyperAfnan/Mconnect/issues/24) |
| `disable_wireless_adb()` fails for mDNS serials when `peer_ip` is `None` | Disconnect while phone is offline may leave ADB connected | Disconnect before dropping Wi-Fi | [#25](https://github.com/HyperAfnan/Mconnect/issues/25) |
| `screen_share::stop_and_power_off()` sends `KEYCODE_POWER` (26) | Can wake screen instead of sleeping if already off | Use `screen stop` if screen is already dark | [#31](https://github.com/HyperAfnan/Mconnect/issues/31) |
| `wireless_adb::pair_for_peer()` passes pairing code in argv | Visible briefly in local process list (CLI `--stdin` already protects Dux) | Run on single-user desktop | [#32](https://github.com/HyperAfnan/Mconnect/issues/32) |

## Android UI, Notifications, Clipboard & Integrations

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| Placeholder launcher icon & non-saveable Compose screen state | Default Android robot icon; rotation may reset `currentScreen` | Reconnect state recovers automatically from `DeckSession` | [#54](https://github.com/HyperAfnan/Mconnect/issues/54) |
| Unconditional `FLAG_KEEP_SCREEN_ON` & redundant `promoteForeground` calls | Extra battery usage while app stays foregrounded | Background or lock screen when not interacting | [#15](https://github.com/HyperAfnan/Mconnect/issues/15) |
| Notification Privacy Mode leaks title/subtext; unbounded debounce cache | Sensitive notification preview text can appear on desktop | Disable notifications for sensitive apps in filter sheet | [#36](https://github.com/HyperAfnan/Mconnect/issues/36), [#41](https://github.com/HyperAfnan/Mconnect/issues/41), [#44](https://github.com/HyperAfnan/Mconnect/issues/44) |
| D-Bus notification listener does not reconnect on bus restart; Mute App not persisted | Desktop mute rules reset on restart | Re-mute or configure `ignored_packages` in `config.toml` | [#39](https://github.com/HyperAfnan/Mconnect/issues/39), [#40](https://github.com/HyperAfnan/Mconnect/issues/40) |
| Android clipboard echo hashes lack TTL; `set_clipboard` lacks utility timeout | Repeated identical copy may suppress until another copy | Copy a different value or re-paste | [#42](https://github.com/HyperAfnan/Mconnect/issues/42) |
| `obs.rs` opens fresh WS every 3 s without timeouts; Niri-only window focus | Extra OBS log noise and no-op focus button outside Niri | Close OBS card/ignore focus button on other compositors | [#35](https://github.com/HyperAfnan/Mconnect/issues/35), [#47](https://github.com/HyperAfnan/Mconnect/issues/47), [#89](https://github.com/HyperAfnan/Mconnect/issues/89) |
| `process_kill` has no confirmation dialog & blocks Tokio briefly | Accidental tap kills process immediately | Choose rows carefully | [#38](https://github.com/HyperAfnan/Mconnect/issues/38), [#45](https://github.com/HyperAfnan/Mconnect/issues/45) |
| `targetSdk` is still `34` | Behind current Android 15/16 targetSdk | Planned upgrade alongside decomposition | [#80](https://github.com/HyperAfnan/Mconnect/issues/80) |
| Hardware audio test (`test_phone_mic_lifecycle`) is ignored by default | Requires live PipeWire session | Run explicitly with `--ignored` on desktop | — |

## Related

- [`security.md`](./security.md)
- [`connectivity.md`](./connectivity.md)
- [`troubleshooting.md`](./troubleshooting.md)
- [`testing.md`](./testing.md)

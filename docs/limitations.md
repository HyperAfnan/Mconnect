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
> wireless ADB spaced mDNS parsing (`#92`).

---

## Security & Transport

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| Silent plaintext `ws://` fallback if TLS identity setup fails | Daemon logs a warning and starts unencrypted instead of aborting | Verify TLS fingerprint logs on startup; inspect `~/.config/deck/{cert,key}.pem` | [#8](https://github.com/HyperAfnan/Mconnect/issues/8) |
| Unauthenticated `ping` answered and resets idle timeout | Unauthenticated sockets can stay open by sending JSON pings | Keep daemon on a private LAN (`allow_only_private_network = true`) | [#9](https://github.com/HyperAfnan/Mconnect/issues/9) |
| Malformed `hello`/`pair_request` drops silently | Bypasses auth failure rate limiting | Keep daemon on a private LAN | [#3](https://github.com/HyperAfnan/Mconnect/issues/3) |
| Denied pairing leaves WebSocket open | Client must close socket after `PAIRING_DENIED` | None; client handles close on denial | [#10](https://github.com/HyperAfnan/Mconnect/issues/10) |
| Revocation reload updates `mtime` before parse succeeds | Transient TOML parse failure can delay reload until next write | Re-save `trusted_devices.toml` if a reload error is logged | [#11](https://github.com/HyperAfnan/Mconnect/issues/11) |
| Non-volatile TLS pinning fields on Android | Potential cross-thread visibility race on reconnect | Reconnect if a pinning mismatch occurs immediately after pairing | [#12](https://github.com/HyperAfnan/Mconnect/issues/12) |
| Self-signed cert uses `1975–4096` validity & default CN | Cosmetic certificate metadata quirk; pinning still protects identity | None | [#16](https://github.com/HyperAfnan/Mconnect/issues/16) |
| Default bind is `0.0.0.0`; UDP discovery ignores `server.bind_address` | Reachable on all local interfaces (filtered by `is_trusted_peer_ip()`) | Restrict ports `8765`/`8766` via firewall | [#7](https://github.com/HyperAfnan/Mconnect/issues/7) |
| One-way TLS + static bearer token | Not yet upgraded to mutual TLS (mTLS) | Use on trusted networks; revoke unused devices | [#78](https://github.com/HyperAfnan/Mconnect/issues/78) |
| `EncryptedSharedPreferences` deprecated | Planned migration to Jetpack DataStore + Google Tink | None required today | [#77](https://github.com/HyperAfnan/Mconnect/issues/77) |

## Daemon, CLI & Multi-Client

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| `mconnect --config <file>` ignores custom dir for state/TLS/identity | Secondary config files still share `~/.config/deck/` for keys/state | Run under separate `XDG_CONFIG_HOME` when testing | [#4](https://github.com/HyperAfnan/Mconnect/issues/4) |
| Multi-client runtime state corruption & cross-session teardown | Disconnecting one phone can interfere with shared runtime/feature state | Pair/connect one active phone at a time | [#5](https://github.com/HyperAfnan/Mconnect/issues/5) |
| Control socket silently drops malformed JSON / lacks timeout | Stalled local clients can hang a reader task | Local `0600` socket only | [#13](https://github.com/HyperAfnan/Mconnect/issues/13) |
| Unauthenticated WS triggers 3 s host metrics/OBS/Discord polling | Extra idle polling even with no authenticated client | Disconnect unused sockets | [#37](https://github.com/HyperAfnan/Mconnect/issues/37) |
| Last clipboard snippet persists on disk while disconnected | `mconnect-state.json` keeps last 80-char preview until overwritten | Avoid copying secrets while sync is active | [#14](https://github.com/HyperAfnan/Mconnect/issues/14), [#43](https://github.com/HyperAfnan/Mconnect/issues/43) |

## Camera, Audio & Recording

| Limitation | Effect | Workaround | Issue |
|---|---|---|---|
| Camera codec/resolution/FPS hardcoded to H.264 `1920x1080` @ `30fps` | No UI selector for `720p`/`480p`, `60fps`, or MJPEG | Use 5 GHz Wi-Fi or USB tethering for bandwidth | — |
| Unvalidated `preferred_device`, `fps`, and `port` in `camera_start` | Invalid values fail in FFmpeg or bind calls | Use defaults from Android app | [#18](https://github.com/HyperAfnan/Mconnect/issues/18) |
| Camera ingest listener exits on first bad connection & broadcasts `session_token` | Failed probe requires restarting camera stream | Restart camera from app | [#19](https://github.com/HyperAfnan/Mconnect/issues/19) |
| IPv6 camera endpoint parsing breaks on bracketed addresses | Virtual camera connection fails over literal IPv6 endpoints | Connect via IPv4 LAN address | [#6](https://github.com/HyperAfnan/Mconnect/issues/6) |
| `PhoneMicStreamer.stopStreaming()` / `PhoneCameraStreamer.stopStreaming()` races | Rare double-release on rapid toggle; lens switch drops custom res | Re-toggle mic/camera if it fails to restart | [#20](https://github.com/HyperAfnan/Mconnect/issues/20), [#30](https://github.com/HyperAfnan/Mconnect/issues/30) |
| `OpusEncoderWrapper` drops/shifts frames on `INFO_OUTPUT_FORMAT_CHANGED` | Brief glitch at stream start | None | [#21](https://github.com/HyperAfnan/Mconnect/issues/21) |
| Recordings use `/tmp/mconnect_recordings` without explicit `0700` & 1 s IDs | World-readable parent dir risk; back-to-back calls within 1 s collide | Avoid starting two recordings in the same second | [#23](https://github.com/HyperAfnan/Mconnect/issues/23), [#85](https://github.com/HyperAfnan/Mconnect/issues/85) |
| Recording stop re-broadcasts sent chunks; stitcher deletes on raw concat fallback | Extra sync traffic or degraded output on stitch failure | Verify final file with `ffprobe` | [#28](https://github.com/HyperAfnan/Mconnect/issues/28) |
| Hardcoded PCI card ID & fragile `pkill` regex in `discord.rs` | Portability issues on non-matching hardware | Check `packaging/50-mconnect-mic.conf` | [#26](https://github.com/HyperAfnan/Mconnect/issues/26), [#27](https://github.com/HyperAfnan/Mconnect/issues/27) |
| `audio_router` marks failed switches active & polls when disconnected | Status can drift from actual PipeWire sink | Toggle auto-routing off if undesired | [#29](https://github.com/HyperAfnan/Mconnect/issues/29), [#82](https://github.com/HyperAfnan/Mconnect/issues/82) |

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
| `clipboard_get` wire response schema mismatch | Diverges from `protocol/v1.md` contract | Both sides currently interoperate; fix tracked | [#2](https://github.com/HyperAfnan/Mconnect/issues/2) |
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

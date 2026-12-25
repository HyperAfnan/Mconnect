# Known Limitations

| | |
|---|---|
| **Audience** | Everyone |
| **Status** | Partial |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | This page; per-item links point at the owning subsystem |

Current gaps, stated plainly. Each item describes the user-visible effect, the workaround, and where the detail lives.
This is not the internal audit; it is the honest state of the product.

## Security and transport

| Limitation | Effect | Workaround |
|---|---|---|
| Plaintext `ws://` transport | Token, commands, telemetry, and audio are visible to anyone who can sniff the LAN | Use only on a trusted network; firewall port 8765 |
| No certificate pinning / TLS | No protection against active interception | None |
| No desktop approval during pairing | Scanning the QR immediately grants a permanent token | Keep the QR off shared screens; regenerate if exposed |
| `trusted_devices.toml` is plaintext, default permissions | Local users/processes can read bearer tokens | `chmod 600`, restrict `~/.config/deck` |
| Revocation requires a daemon restart | A revoked phone keeps working until restart | `mconnect devices --revoke` then `systemctl --user restart mconnect` |
| Default bind is `0.0.0.0` | Reachable on every interface | Set `server.bind_address` or firewall the port |
| No auth rate limiting / frame-size cap | Unthrottled token attempts; oversized frames accepted | Trusted networks only |
| `allowBackup="true"` on Android | Encrypted prefs may be backed up without their Keystore key | Disable backup for the app |

Details: [`security.md`](./security.md).

## Pairing and discovery

| Limitation | Effect | Workaround |
|---|---|---|
| Pairing token is persisted before approval | A failed pairing still shows as PAIRED in Discovery | Re-pair; expect an auth error |
| Discovery list is not cleared on stop | Stale machines with dead IPs remain visible | Restart the app |
| Discovery restarts on every foreground cycle | Some OEM NSD implementations fail to restart cleanly | Press Refresh; restart the app if needed |
| mDNS is blocked by client isolation / guest Wi-Fi | No machines found | Use the same subnet |
| Reconnect dials `127.0.0.1` on alternate attempts | One guaranteed-failing retry on a normal LAN | Wait for the next attempt |

Details: [`connectivity.md`](./connectivity.md).

## Android lifecycle

| Limitation | Effect | Workaround |
|---|---|---|
| Screen state is `remember`, not saveable | Rotation briefly shows Discovery before returning to the deck | None; state recovers from the session |
| Discovery runs while on the control deck | Unnecessary battery/network work | None |
| No Android tests | Regressions rely on manual QA | Follow [`testing.md`](./testing.md) |
| Rotating during a mic start is handled, but the UI may briefly show the previous state | Cosmetic | Re-open the deck |

## Audio

| Limitation | Effect | Workaround |
|---|---|---|
| Capture setup is synchronous on the thread that starts it | A small pause when enabling the mic | None |
| Capture job is not joined before release | Rare double-release race on teardown | Reconnect if the mic fails to restart |
| Source mode change restarts capture | Brief audible gap | Avoid switching during a call |
| Close-talk `MIC` is the default | Far-field pickup needs the Desk mode toggle | Enable Desk (Far-Field) |
| No audio-focus handling | Other apps may duck/route audio independently | Manage devices manually |
| `desx_mic` is set as the default source | Other apps automatically switch their input to the phone | Stop the mic when not in use |

Details: [`audio.md`](./audio.md).

## Recording

| Limitation | Effect | Workaround |
|---|---|---|
| Discord detection relies on a `recStream` heuristic | The card can be missing if Discord changes its stream | None |
| Desktop segments are deleted on phone ack, before stitching | A later stitch failure loses the desktop copy | Keep the phone; verify with `ffprobe` |
| Segments can be dropped if the broadcast channel lags | Gaps in a long recording | Prefer a stable Wi-Fi link |
| Phone path uses MediaStore | On API < 29 a fallback path uses `Environment.DIRECTORY_RECORDINGS`, which is API 31+ | Known gap on old devices |
| No confirmation before killing a process | Accidental termination is immediate | Choose rows carefully |

Details: [`features/discord-recording.md`](./features/discord-recording.md).

## Integrations

| Limitation | Effect | Workaround |
|---|---|---|
| OBS WebSocket authentication is unsupported | Cannot connect to password-protected OBS | Disable OBS auth |
| New OBS connection every 3 seconds | Extra OBS log noise and CPU | None |
| OBS window focus is Niri-only | Button is a no-op on other compositors | Ignore the button |
| Audio routing overrides manual sink choice every 5 s | Output changes back automatically | Toggle Auto Audio Routing off |
| Audio routing priority is fixed (BT > USB > wired) | No per-device preference | Manual mode |

Details: [`features/obs-studio.md`](./features/obs-studio.md), [`features/audio-routing.md`](./features/audio-routing.md).

## Operations and tooling

| Limitation | Effect | Workaround |
|---|---|---|
| No CI pipeline | Regressions are caught locally only | Follow the QA matrix |
| No `LICENSE` file | Redistribution terms are undefined | Add one before publishing |
| `packaging/app-debug.apk` is committed | Repository bloat and stale binaries | Prefer release attachments |
| No Android release signing config | `assembleRelease` is not production-ready | Configure signing in `build.gradle.kts` |
| Hardware tests are not hermetic | `cargo test` can hijack the microphone | Run filtered suites (see [`testing.md`](./testing.md)) |

## Related

- [`security.md`](./security.md)
- [`troubleshooting.md`](./troubleshooting.md)
- [`testing.md`](./testing.md)
- [`decisions/`](./decisions/README.md)

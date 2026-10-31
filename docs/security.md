# Security

| | |
|---|---|
| **Audience** | Operators, auditors, contributors |
| **Status** | Partial |
| **Verified against** | `b93b65f` + working tree, 2026-10-31 |
| **Source of truth** | `linux/deckd/src/{server,pairing,identity,config}.rs`, `android/.../pairing/PairingManager.kt`, `AndroidManifest.xml` |

This page describes what desx protects, what it does not, and how to reduce risk on an untrusted network. It is
deliberately explicit about gaps: the current transport is plaintext, and the pairing flow is weaker than the original
design.

> **Status: Partial.** Do not treat desx as secure on a network you do not control. See
> [`limitations.md`](./limitations.md).

## Assets

| Asset | Impact if compromised |
|---|---|
| Desktop control channel | Launch apps, kill processes, lock the session, control OBS, start/stop recordings |
| Phone microphone stream | Live room audio from the phone |
| Desktop audio capture | Discord/voice audio recorded to the phone |
| Auth tokens | Persistent access until revoked |
| Recordings | Call audio saved on the phone |

## Threat model

| Adversary | Capability | Current exposure |
|---|---|---|
| Same-LAN passive sniffer | Reads plaintext WebSocket traffic | **Full exposure**: tokens, commands, telemetry, and Opus/PCM audio |
| Same-LAN active attacker | Connects to port 8765 | Can attempt pairing with a stolen/guessed token; can send commands only with a valid token |
| Malicious app on the phone | Reads app storage | Mitigated by `EncryptedSharedPreferences` |
| Stolen phone | Has the paired token | Can control the desktop until the device is revoked |
| Revoked phone | Token removed from the file | **Still authorized** until the daemon restarts |
| Malicious desktop process | Runs as the same user | Out of scope; it can already do everything |

## Implemented controls

- **Authentication:** every connection must present a device id and token that match `trusted_devices.toml`
  (`server.rs`). Unauthenticated commands are rejected and the socket closes.
- **Pairing token:** random (two UUIDs), single-use, 60-second expiry, delivered out of band via QR.
- **Allowlisted actions:** the daemon never executes arbitrary shell. Every action is an explicit match in
  `actions/mod.rs`; unknown actions return an error.
- **Process-kill guards:** PID ≤ 2, the daemon itself, and a list of critical components are refused.
- **Identity file:** `identity.json` is created with mode `0600`.
- **Android token storage:** `EncryptedSharedPreferences` backed by an Android Keystore `MasterKey`
  (AES-256-GCM values, AES-256-SIV keys), with a legacy-migration path.
- **No inbound shell / file API:** there is no generic execution or filesystem endpoint.
- **Logging:** commands and auth failures are logged with device ids, without tokens.

## Known gaps

These are current facts, tracked in [`limitations.md`](./limitations.md) and
[`decisions/0006`](./decisions/0006-plaintext-websocket-pending-tls.md).

| Gap | Consequence | Mitigation today |
|---|---|---|
| Transport is plaintext `ws://` | Token and audio are readable on the LAN | Use only on a trusted network; firewall port 8765 to known hosts |
| No TLS / certificate pinning | No protection against active MITM | None |
| `security.require_approval` not enforced | A QR scan alone grants a permanent token | Keep the QR off cameras/screenshots; regenerate if leaked |
| `trusted_devices.toml` stores tokens in plaintext | Any process/user reading the file gets persistent access | Restrict `~/.config/deck` permissions manually |
| Revocation is file-only | Revoked device keeps working until restart | Restart `deckd` after revoking |
| Default bind `0.0.0.0` | Reachable on every interface, including VPN/tether | Set `server.bind_address` to the LAN address or firewall the port |
| No frame-size limit | A peer can send oversized frames and consume memory | None |
| `allowBackup="true"` | Encrypted prefs may be backed up without their Keystore key | Set to `false` / exclude them |
| OBS WebSocket auth unsupported | Cannot connect to a password-protected OBS | Disable OBS auth or keep OBS bound to localhost |
| No auth rate limiting | Token guessing is unthrottled (tokens are large UUIDs) | None |

## Hardening checklist for operators

1. Bind to the LAN address rather than `0.0.0.0`, or firewall port 8765 to your phone's address.
2. Only pair on a network you trust; a café/office LAN exposes the plaintext channel.
3. `chmod 700 ~/.config/deck` and `chmod 600 ~/.config/deck/trusted_devices.toml`.
4. Rotate the pairing after losing a phone: `deckd devices --revoke <id>` **and restart the daemon**.
5. Keep the display locked when running `deckd pair`; the QR contains the token.
6. Treat the phone as a credential: lock screen, encryption, no sideloaded APKs.
7. Review `journalctl --user -u deckd` for unexpected `Untrusted client` or `Pairing token rejected` lines.

## Android permissions

| Permission | Why | Risk |
|---|---|---|
| `CAMERA` | QR pairing | Only used on the pairing screen |
| `RECORD_AUDIO` | Phone microphone | Active only while the mic is on; the FGS shows a notification |
| `POST_NOTIFICATIONS` | Foreground-service notification | Required for transparency on API 33+ |
| `FOREGROUND_SERVICE*`, `WAKE_LOCK` | Keep the session/mic alive | Visible via the notification |
| Network/Wi-Fi/multicast | Discovery | Local only |

The manifest also sets `usesCleartextTraffic="true"` to allow `ws://`. When TLS lands, this must be removed.

## Related

- [`connectivity.md`](./connectivity.md)
- [`daemon.md`](./daemon.md)
- [`limitations.md`](./limitations.md)
- [`decisions/0006-plaintext-websocket-pending-tls.md`](./decisions/0006-plaintext-websocket-pending-tls.md)

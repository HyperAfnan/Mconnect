# Security & Threat Model

| | |
|---|---|
| **Audience** | Operators, security auditors, contributors |
| **Status** | Implemented with Documented Scope |
| **Verified against** | v1.0.0 release prep, 2026-12-28 |
| **Source of truth** | `linux/mconnect/src/{server,pairing,tls,identity,config}.rs`, `linux/mconnect/src/actions/{mod,clipboard,processes,discord}.rs`, `android/app/src/main/java/dev/desx/{pairing/PairingManager,connection/TlsPinningTrustManager,widget/WidgetActionReceiver}.kt` |

This document defines the security architecture, implemented cryptographic controls, trust boundaries, threat model, and
operational recommendations for MConnect.

---

## 1. Protected Assets & Impact

| Asset | Sensitivity | Impact if Compromised |
|---|---|---|
| **Desktop Control Channel** | Critical | Unauthorized app launch, session lock, process termination, OBS scene switching, wireless ADB/screen control. |
| **Virtual Webcam Stream** | High (Privacy) | Video feed captured by desktop applications (`/dev/video10`). |
| **Phone Microphone Stream** | High (Privacy) | Live audio feed captured by PipeWire desktop source (`desx_mic`). |
| **Desktop Clipboard Sync** | High (Privacy) | Exposure of copied passwords, tokens, or personal snippets. |
| **Device Trust Metadata** | High | Pinning spoofing or unauthorized device entry; **no static bearer tokens are stored on disk** as of protocol v2 (`#78`). |
| **TLS Private Key** | Critical | Impersonation of the daemon to paired Android clients. |

---

## 2. Threat Model & Boundaries

| Adversary Profile | Attack Vector | Implemented Mitigation |
|---|---|---|
| **Local LAN Passive Sniffer** | Inspects Wi-Fi / Ethernet packets | WebSocket (`:8765`) and camera ingest (`:8766`) run over TLS (`server.tls_enabled = true` by default; Android `usesCleartextTraffic="false"`). |
| **Local LAN Active MITM** | Intercepts connection with rogue self-signed certificate | Android pins the daemon's SHA-256 certificate fingerprint (`TlsPinningTrustManager`) using constant-time `MessageDigest.isEqual()`; connections with missing or mismatched fingerprints are rejected. |
| **Non-LAN / Public Endpoint** | Connects from outside private networks | When `server.allow_only_private_network = true` (default), `is_trusted_peer_ip()` drops connections outside loopback, private RFC 1918, link-local, or IPv6 ULA ranges on both WebSocket and camera ingest sockets. |
| **Brute Force Auth / Pairing** | Guesses pairing tokens or attempts unauthenticated connections | Pairing tokens are two concatenated 128-bit UUIDs expiring in `60 s`, single-use, and compared via `constant_time_eq()`. Mandatory client certificates prevent device-ID spoofing (`CERT_MISMATCH`). Failed auth incurs progressive backoff starting at 5 failures and a 60-second IP lockout at 10 failures. |
| **Unapproved QR Scan** | Scans an exposed QR code | `security.require_approval = true` (default) requires explicit desktop approval via notification, Dux Control Center, or `mconnect pair --approve` before the client certificate fingerprint is trusted. |
| **Malicious Android App** | Reads tokens or invokes widget actions | Pairing metadata is encrypted via Jetpack DataStore + Google Tink `AES256_GCM` (`TinkAeadManager`, Android Keystore master key, self-healing on corruption; `allowBackup="false"`, `fullBackupContent="false"`). The mTLS client private key never leaves Android Keystore (`ClientKeyManager`). Privileged widget `TOGGLE_*` actions live in unexported `WidgetActionReceiver` (`android:exported="false"`). |
| **Rogue Inbound Commands / Payloads** | Sends shell strings, oversized frames, or traversal paths | **Zero arbitrary shell execution.** All actions are strictly allowlisted in `actions/mod.rs`. Pre-auth text frames are capped at `64 KiB`; incoming WS frames default to `1.25 MiB` (derived from `clipboard.max_size_bytes`); binary mic chunks are capped at `4 KiB`; `discord_chunk_ack` strictly validates `^vc_[0-9]{1,20}_[0-9a-f]{32}$`, server-side session ownership, and SHA-256 digest. |
| **LAN Connection Flood / Resource Exhaustion** | Opens many half-open TCP/TLS/WS sockets (no credentials needed) to exhaust descriptors or make `accept()` fail | At most `64` concurrent unauthenticated connections (`MAX_PREAUTH_CONNECTIONS`; excess sockets closed immediately); TLS and WebSocket handshakes are bounded at `10 s` (`TLS_HANDSHAKE_TIMEOUT`, `WS_HANDSHAKE_TIMEOUT`) and unauthenticated sessions idle out at `10 s` (`WS_AUTH_TIMEOUT`); the accept loop survives `EMFILE`/`ENFILE`/`ENOMEM`/`ENOBUFS` with bounded backoff (`25 ms`–`500 ms`) and keeps serving instead of terminating the HTTP listener. |
| **Privilege Escalation** | Targets host system processes | `mconnect` runs as an unprivileged user (`systemd --user`). Process termination rejects PID ≤ 2, its own PID, and critical desktop components. |

---

## 3. Implemented Security Controls

### TLS Transport & Certificate Pinning

- **Daemon identity (`tls.rs`):** Generates or loads a self-signed ECDSA P-256 certificate (`cert.pem`) and private key
  (`key.pem`) under `~/.config/deck/`, enforcing `0600` file permissions. Legacy Ed25519 certs are auto-migrated to
  ECDSA P-256 for Android BoringSSL/Conscrypt compatibility.
- **Pinning (`TlsPinningTrustManager.kt`):** The QR payload carries `cert_fingerprint_sha256`. Android validates the
  server certificate chain against this pinned fingerprint with `MessageDigest.isEqual()`. Hostname verification is
  bypassed strictly because authenticity is anchored to the pinned certificate fingerprint across dynamic LAN IPs.
- **Camera stream TLS (`actions/camera.rs`):** Port `8766` shares `CAMERA_TLS_ACCEPTOR`, enforces `is_trusted_peer_ip()`,
  and authenticates the stream with a 128-bit random hex `session_token` compared with `constant_time_eq()`.
- **Fail-closed TLS:** When `server.tls_enabled = true`, if loading or generating the TLS identity fails at daemon
  startup, `DeckServer::bind()` returns `ServerError::Tls` and exits instead of falling back to plaintext.

### Network Boundary Enforcement (`is_trusted_peer_ip`)

`linux/mconnect/src/server.rs` allows peer IPs only if they satisfy:
- **IPv4:** `is_loopback()`, `is_private()`, or `is_link_local()` (including IPv4-mapped IPv6 addresses).
- **IPv6:** `is_loopback()`, `is_unicast_link_local()`, or `is_unique_local()`.

Public/routable addresses are dropped before TLS negotiation when `server.allow_only_private_network = true` (default).

### Mutual TLS (mTLS), Out-of-Band Pairing & Revocation (Protocol v2)

1. **Out-of-Band QR Code:** Pairing tokens (`<uuid>-<uuid>`) are shown via terminal ASCII QR, Dux popup, or a `0600` PNG
   file — never broadcast over mDNS or UDP beacons.
2. **Short-Lived Ephemeral Sessions:** Stored in memory and `~/.config/deck/active_pairing.json` (`0600`) with a 60-second
   TTL; deleted immediately on consumption or via `mconnect pair --cancel` (symlink-safe).
3. **Mandatory Client Certificates (`tls.rs`, `ClientKeyManager.kt`):** Android generates a device-bound ECDSA P-256
   keypair inside Android Keystore (`CN=<device_id>`, alias `desx_mtls_client_v2`, including `DIGEST_NONE` for Conscrypt
   `NONEwithECDSA` TLS signing). The daemon's
   `PinningClientCertVerifier` requires every TLS connection (WebSocket `:8765` and camera ingest `:8766`) to present a
   client certificate and prove possession of the private key during the TLS handshake.
4. **Fingerprint-Only Trust Store:** With `security.require_approval = true`, the operator must explicitly accept before
   only `client_cert_fingerprint_sha256` (zero bearer secrets) is written to `trusted_devices.toml` (`0600`). Legacy
   v1 token-only entries are dropped cleanly on load.
5. **Live Revocation:** Removing a device via `mconnect devices --revoke <id>` (or the Dux Control Center) is routed
   through control-socket IPC (`devices_revoke`): the daemon atomically rewrites `trusted_devices.toml`, evicts the
   device via `disconnect_tx`, and immediately sends `auth_error("REVOKED", ...)` to active sessions. `devices_reload`
   reloads the trust store on demand.
6. **Encrypted Local Storage:** `PairingManager` persists pairing metadata in Jetpack DataStore encrypted with Google
   Tink `AES256_GCM` (`desx_master_key_v1` in Android Keystore, AAD `desx_pairing_v1`) and refuses plaintext fallback.

### Frame Limits & Pre-Auth Guards

- **Pre-auth connection cap:** `64` concurrent unauthenticated connections (`MAX_PREAUTH_CONNECTIONS`, a semaphore in
  `DeckServer::run`). A permit is held from `accept()` through the TLS handshake, WebSocket upgrade, and pre-auth
  `hello` / `pair_request`, and is released once authentication succeeds or on every early-return/disconnect path.
  Connections arriving when the cap is exhausted are dropped immediately (logged at `warn`), so a LAN peer cannot park
  file descriptors indefinitely with idle unauthenticated sockets.
- **Handshake timeouts:** `TLS_HANDSHAKE_TIMEOUT = 10 s` and `WS_HANDSHAKE_TIMEOUT = 10 s` drop peers that connect
  without completing the TLS handshake or the WebSocket HTTP upgrade. Unauthenticated sessions that complete the
  upgrade but never authenticate are additionally closed after `WS_AUTH_TIMEOUT = 10 s`.
- **Accept-loop resilience:** recoverable `accept()` errors are logged and the loop continues; descriptor/memory
  exhaustion (`EMFILE`, `ENFILE`, `ENOMEM`, `ENOBUFS`) uses a bounded exponential backoff (`25 ms` → `500 ms`) so the
  WebSocket listener stays alive through an fd flood and resumes accepting once sockets are released. Only fatal
  listener errors (`EBADF`, `ENOTSOCK`, `EINVAL`, `EOPNOTSUPP`) stop the accept loop.
- **Pre-auth text cap:** `64 KiB` (`PRE_AUTH_MAX_TEXT_BYTES`). Larger unauthenticated text frames receive
  `auth_error("PAYLOAD_TOO_LARGE", ...)` and close.
- **WebSocket frame/message cap:** Derived from `clipboard.max_size_bytes` (`ws_limits_for_clipboard()`):
  `clamp(max_size_bytes + 256 KiB headroom, 64 KiB, 4 MiB)`. With the default `1 MiB` clipboard cap, both
  `max_frame_size` and `max_message_size` are `1,310,720` bytes (`1.25 MiB`). When clipboard sync is disabled or `0`,
  the limit falls back to `64 KiB`.
- **Binary mic chunks:** Capped at `4,096` bytes (`4 KiB`).

### Strict Action Allowlisting

`linux/mconnect/src/actions/mod.rs` dispatches commands via an exhaustive `match` expression with zero shell
interpolation:

- **Audio & Routing:** `audio_volume_up`, `audio_volume_down`, `audio_mute_toggle`, `audio_auto_route_toggle`,
  `audio_route_device_now`, `audio_auto_route_get_state`, `audio_bridge_start`, `audio_bridge_stop`,
  `audio_bridge_set_mode`, `audio_bridge_get_state`, `phone_audio_device_state`
- **System:** `system_lock`, `process_kill`
- **OBS Studio:** `obs_set_scene`, `obs_toggle_record`, `obs_toggle_virtual_cam`, `obs_toggle_source`
- **Discord & Phone Mic:** `discord_record_toggle`, `discord_record_start`, `discord_record_stop`,
  `discord_mic_toggle`, `discord_mic_start`, `discord_mic_stop`, `discord_chunk_ack`
- **Virtual Camera:** `camera_start`, `camera_stop`, `camera_set_control`, `camera_get_state`
- **Notifications & Clipboard:** `notification_post`, `notification_remove`, `clipboard_set`, `clipboard_get`
- **Wireless ADB & Screen Share:** `adb_wireless_connect`, `adb_wireless_disconnect`, `adb_wireless_get_state`,
  `adb_wireless_report`, `adb_wireless_pair`, `screen_share_start`, `screen_share_stop`, `screen_share_get_state`

### Process Termination Protection

`actions/processes.rs` validates every `process_kill` request before signalling:
- Strictly parses `pid` in `1..=i32::MAX` (rejecting negative/zero/overflow values before calling `libc::kill()`).
- Rejects PID ≤ 2 (`init`, `systemd`) and the daemon's own PID.
- Rejects critical desktop infrastructure checked case-insensitively against `/proc/<pid>/comm` (including `systemd`,
  `mconnect`, `niri`, `sway`, `hyprland`, `kwin_wayland`, `gnome-shell`, `Xorg`, `Xwayland`, `waybar`, `dms`,
  `quickshell`, `pipewire`, `pipewire-pulse`, `wireplumber`, `pulseaudio`, `dbus-daemon`, `dbus-broker`, `polkitd`,
  `login`, `agetty`, `init`).

### Clipboard Privacy, Echo Suppression & Size Cap

1. **Echo Suppression:** Copy events are hashed with a single `u64` `std::collections::hash_map::DefaultHasher`
   (`last_set_hash` with a `2000 ms` suppression window, plus `last_desktop_hash`) to prevent reflection loops.
2. **Sensitive MIME Filtering:** `clip-hook` inspects `wl-paste --list-types` and skips selections containing
   `passwordManagerHint`, `text/x-moz-password`, or `application/x-secret`.
3. **Payload Size Cap:** `config.clipboard.max_size_bytes` defaults to `1,048,576` bytes (`1 MiB`), enforced in both
   `set_clipboard_with_limit()` and the Android sender (`ClipboardSyncManager.kt`). The clipboard Unix socket
   (`mconnect-clipboard.sock`) is bound with mode `0600` and refuses to remove symlinks.

### Recording Chunk Validation (`discord_chunk_ack`)

`actions/discord.rs` strictly validates `session_id` against `^vc_[0-9]{1,20}_[0-9a-f]{32}$` plus single `Component::Normal`
check, looks up the server-owned directory from `RECORDING_SESSIONS` (never interpolating raw wire strings into paths),
verifies constant-time SHA-256 digest match against `sent_chunks`, verifies regular-file / non-symlink metadata and
canonical containment inside `$XDG_STATE_HOME/mconnect/recordings` (`0700`), and parses non-negative `chunk_index` values
before deletion.

### Android Component Isolation

- `DeckActionsWidgetProvider` is exported only for `APPWIDGET_UPDATE`.
- All 5 custom `TOGGLE_*` widget actions are dispatched via explicit, package-scoped, `FLAG_IMMUTABLE` `PendingIntent`s
  to `WidgetActionReceiver` (`android:exported="false"`, no intent filter).
- `android:allowBackup="false"`, `android:fullBackupContent="false"`, and `android:usesCleartextTraffic="false"` are set
  in `AndroidManifest.xml`.

### Android In-App Updater

- **Isolated client:** The updater uses a dedicated plain `OkHttpClient` (system trust) for the fixed HTTPS GitHub
  Releases API; it never reuses the certificate-pinned deck connection client.
- **Allowlisted sources:** APK and `SHA256SUMS.txt` URLs must start with
  `https://github.com/HyperAfnan/Mconnect/releases/download/`; drafts are ignored and prerelease tags are only considered
  when the installed app is itself a prerelease/dev build.
- **Verified downloads:** APKs are streamed to the app-private `cacheDir/updates/` with a 100 MB cap, SHA-256 is computed
  while writing, and the digest must match the release's `SHA256SUMS.txt` entry; mismatches delete the file and fail
  closed.
- **User-confirmed install:** `REQUEST_INSTALL_PACKAGES` is used only to hand the verified APK to the Android system
  installer via `FileProvider` (`dev.desx.fileprovider`, `updates/`). Android still requires the user to enable
  "Install unknown apps" and confirm installation; the system enforces matching signing keys on upgrade. No update is
  downloaded unless the user triggers it or opts into "Install updates automatically" (default off).

### Android Debugging Settings (Screen Share & Wireless ADB)

- **Explicit confirmation:** when `WRITE_SECURE_SETTINGS` is granted and Wireless Debugging is off, starting a
  wireless screen share requires an in-app `AlertDialog` confirmation explaining that Developer Options and
  Wireless Debugging will be enabled and later restored. Quick Settings tile and widget surfaces have no dialog
  and refuse to start screen share in that state (message shown; no `Settings.Global` writes, no `screen_share_start`).
- **Wireless ADB:** the explicit "Enable & Connect" action may enable its prerequisites, but shows a disclosure and
  routes through `TempDevModeController`; it is restored on disconnect/remote disable.
- **Feature-scoped restore:** prior `development_settings_enabled` / `adb_wifi_enabled` values are persisted per
  feature (`TempDevFeatureRecord` in `desx_temp_dev_mode_prefs`); restore disables only settings the feature turned
  on, preserves user-owned on-values and temporary-developer-mode state, survives process death, and runs on
  screen-share stop (phone- or desktop-initiated), explicit disconnect, wireless-ADB teardown, and cold-start
  reconcile. All writes stay in the `dev.desx.adb` controller/gateway as the single writer.

---

## 4. Operational Hardening Recommendations

1. **Private Subnet:** Do not expose ports `8765` or `8766` to the public internet or untrusted guest networks.
2. **Host Firewall Configuration:** Restrict ingress to trusted local subnets:
   ```bash
   sudo ufw allow from 192.168.0.0/24 to any port 8765 proto tcp
   sudo ufw allow from 192.168.0.0/24 to any port 8766 proto tcp
   ```
3. **Revocation Hygiene:** Use the Dux Shell Control Center or `mconnect devices --revoke <id>` to remove old devices.
4. **Verify File Modes:** Confirm `~/.config/deck/{cert.pem,key.pem,identity.json,trusted_devices.toml}` and
   `$XDG_RUNTIME_DIR/mconnect-*` remain mode `0600`.

---

## 5. Related Documentation

- [`daemon.md`](./daemon.md) — Daemon storage, sockets, and file permissions
- [`connectivity.md`](./connectivity.md) — Discovery, TLS handshake, and pairing approval sequence
- [`limitations.md`](./limitations.md) — Remaining open security and hardening items
- [`operations.md`](./operations.md) — Service isolation and user lingering

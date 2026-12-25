# Security & Threat Model

| | |
|---|---|
| **Audience** | Operators, security auditors, contributors |
| **Status** | Implemented with Documented Scope |
| **Verified against** | `29bb5ce` + working tree, 2026-11-11 |
| **Source of truth** | `linux/mconnect/src/{server,pairing,identity,config}.rs`, `android/.../pairing/PairingManager.kt` |

This document defines the security architecture, implemented cryptographic controls, trust boundaries, threat model, and operational recommendations for MConnect.

---

## 1. Protected Assets & Impact

| Asset | Sensitivity | Impact if Compromised |
|---|---|---|
| **Desktop Control Channel** | Critical | Unauthorized app launch, session lock, process termination, OBS scene switching. |
| **Virtual Webcam Stream** | High (Privacy) | Video feed captured by desktop applications (/dev/video10). |
| **Phone Microphone Stream** | High (Privacy) | Live audio feed captured by PipeWire desktop source (`desx_mic`). |
| **Desktop Clipboard Sync** | High (Privacy) | Exposure of copied passwords, tokens, or personal snippets. |
| **Bearer Authentication Tokens** | High | Persistent command access to the desktop until revoked. |

---

## 2. Threat Model & Boundaries

| Adversary Profile | Attack Vector | Implemented Mitigation |
|---|---|---|
| **Local LAN Passive Sniffer** | Inspects Wi-Fi / Ethernet packets | High risk on open Wi-Fi. Operate only on encrypted WPA2/WPA3 private home networks. |
| **Local LAN Active Attacker** | Attempts to open WebSocket to port 8765 | Unauthenticated connections are rejected and disconnected immediately. Commands require a valid cryptographic bearer token. |
| **Brute Force Pairing** | Attempts guessing pairing session tokens | Pairing tokens are 128-bit UUIDs expiring in 60 seconds. Ephemeral pairing session files are deleted immediately upon consumption. |
| **Malicious Android App** | Attempts reading MConnect auth tokens on phone | Tokens are encrypted in Android Keystore via `EncryptedSharedPreferences` (AES-256-GCM / AES-256-SIV). |
| **Rogue Inbound Commands** | Sends malicious shell strings or payloads | **Zero arbitrary shell execution.** All wire actions are strictly allowlisted against safe, hardcoded function handlers in `actions/`. |
| **Privilege Escalation** | Targets host system processes | `mconnect` runs as an unprivileged user (`systemd --user`). Process termination logic strictly refuses PIDs ≤ 2 and core system binaries. |

---

## 3. Implemented Security Controls

### Cryptographic Bearer Tokens & Out-of-Band Pairing

1. **Out-of-Band QR Code:** Pairing tokens are generated on the desktop and presented visually on screen. They are never broadcasted over mDNS or network beacons.
2. **Short-Lived Ephemeral Sessions:** Pairing sessions exist in memory and in `~/.config/deck/active_pairing.json` with a strict 60-second TTL.
3. **Hardware Keystore Protection:** On Android, `PairingManager` stores tokens using the Android Keystore-backed `MasterKey`:
   ```kotlin
   val masterKey = MasterKey.Builder(context)
       .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
       .build()
   ```

### Strict Action Allowlisting

The daemon refuses all arbitrary shell commands. `linux/mconnect/src/actions/mod.rs` evaluates commands through a sealed `match` expression:
- `audio_volume_set`, `audio_mute_toggle`
- `app_launch` (strictly maps to pre-approved binaries like `xdg-open`, browser, terminal)
- `obs_set_scene`, `obs_toggle_record`
- `camera_start`, `camera_stop`
- `clipboard_set`

### Process Termination Protection

`actions/processes.rs` validates every termination request before sending `SIGTERM` or `SIGKILL`:
- Rejects PID ≤ 2 (`init`, `systemd`).
- Rejects the daemon's own PID.
- Rejects critical desktop infrastructure (`pipewire`, `wireplumber`, compositors like `niri`, `hyprland`, `kwin`, `gnome-shell`).

### Clipboard Privacy & Echo Suppression

1. **Hash Verification:** Copy events are hashed with SHA-256 and checked against the last 5 synchronized snippets to prevent ping-pong reflection loops.
2. **Payload Size Cap:** Maximum clipboard text payload is hardcoded to 256 KB to prevent buffer exhaustion and memory denial-of-service.

---

## 4. Operational Hardening Recommendations

1. **Private Subnet:** Do not expose ports 8765 or 8766 to the public internet or untrusted guest networks.
2. **Host Firewall Configuration:** Restrict ingress to the daemon ports to trusted local IP subnets:
   ```bash
   sudo ufw allow from 192.168.0.0/24 to any port 8765 proto tcp
   sudo ufw allow from 192.168.0.0/24 to any port 8766 proto tcp
   ```
3. **Revocation Hygiene:** Use the Dux Shell Control Center or `mconnect devices --revoke <id>` to prune old or decommissioned phones.

---

## 5. Related Documentation

- [`daemon.md`](./daemon.md) — Daemon storage and file permissions
- [`connectivity.md`](./connectivity.md) — Discovery and cryptographic handshake sequence
- [`operations.md`](./operations.md) — Service isolation and user lingering

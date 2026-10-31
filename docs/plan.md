# Implementation Plan — Linux Control Deck

> **Historical.** This is the original v1 roadmap, kept for context. Current behaviour and status live in the
> [documentation index](./README.md), [limitations](./limitations.md), and the per-subsystem pages.

The goal for v1 is a native Android app that turns an old phone into a wireless control panel for your Arch Linux laptop. The desktop side runs a small Rust daemon that discovers the phone, accepts authenticated connections, and eventually executes system actions.

I'd build the connection foundation first, then add controls. No AI, recording pipeline, elaborate desktop GUI, or multi-distro packaging in the first milestone.

## 1. Define the v1 scope

Included

Android app, Arch daemon, QR pairing, automatic LAN discovery, secure reconnection, button grid, basic audio and application actions, RAM monitoring.

Later

Wireless microphone, meeting recording and summarization, plugin system, advanced profiles, remote access outside the LAN.

## 2. Technology choices

| Layer             | Choice                                                          |
| ----------------- | --------------------------------------------------------------- |
| Android           | Kotlin + Jetpack Compose                                        |
| Async operations  | Kotlin Coroutines and Flow                                      |
| Linux daemon      | Rust + Tokio                                                    |
| LAN discovery     | mDNS/DNS-SD                                                     |
| Connection        | WebSocket over authenticated TLS                                |
| Pairing           | QR code and explicit approval                                   |
| Linux integration | PipeWire, D-Bus, systemd user service                           |
| Configuration     | TOML initially; SQLite only if needed                           |
| Desktop packaging | Arch-native install script/package initially; AppImage optional |

Since this is personal software for Arch, I would get a native installation working before creating an AppImage. A user-level systemd service is easier to debug when the daemon has a stable executable path. Packaging can come after the connection and service lifecycle work.

## 3. Repository structure

Keep the Android client, daemon, and protocol in one repository. This makes it easier to evolve the connection protocol without mismatches between the two applications.

```
deck/
├── android/
│   └── app/
│       └── src/main/
│           ├── java/.../
│           │   ├── ui/
│           │   ├── discovery/
│           │   ├── connection/
│           │   ├── pairing/
│           │   └── actions/
│           └── AndroidManifest.xml
├── linux/
│   └── deckd/
│       ├── src/
│       │   ├── main.rs
│       │   ├── config.rs
│       │   ├── discovery.rs
│       │   ├── server.rs
│       │   ├── pairing.rs
│       │   ├── identity.rs
│       │   ├── protocol.rs
│       │   └── actions/
│       └── Cargo.toml
├── protocol/
│   └── v1.md
├── packaging/
│   ├── deckd.service
│   └── install.sh
└── README.md
```

The `protocol/v1.md` document should define message types, authentication, errors, command IDs, and version compatibility before either client implements the protocol.

## 4. Implementation phases (v1 Roadmap)

### Phase 1: Daemon Foundation & Local Identity
*Desktop core skeleton & configuration baseline*

- Initialize Rust project with Tokio runtime in `linux/deckd`.
- Implement TOML configuration loader reading from `~/.config/deck/config.toml` (with sensible defaults).
- Generate and persist a unique, stable Linux device UUID (`identity.rs`).
- Implement structured logging via `tracing` and `tracing-subscriber`.
- Handle clean signal termination (`SIGINT` / `SIGTERM`) with safe resource deallocation.
- Verify idle resource consumption (< 20MB RSS) running unprivileged.

**Done when:** The daemon starts from the terminal, loads/creates its configuration and device ID, logs structured events, and shuts down cleanly without root access.

---

### Phase 2: Network Discovery & QR Pairing Handshake
*Zero-config discovery and one-time cryptographically backed pairing*

- Advertise `_deck._tcp.local.` via `mdns-sd` on Linux with hostname, port, and device ID TXT records.
- Implement Android discovery using native `NsdManager` and build a discovery screen listing nearby machines.
- Create CLI pairing command on Linux (`deckd pair`) generating a terminal QR code with endpoint, daemon ID, and short-lived one-time pairing token.
- Implement Android camera QR scanner and pairing submission.
- Prompt for explicit approval on the Linux desktop; store pinned certificate/public key in Android Keystore and trusted device credentials in `~/.config/deck/trusted_devices.toml`.

**Done when:** The Android app automatically discovers the Arch laptop on the Wi-Fi network and completes a one-time secure pairing without manual IP entry.

---

### Phase 3: Secure Transport & Resilient Reconnection
*Authenticated persistent channel and robust connection lifecycle*

- Implement TLS + WebSocket server (`tokio-tungstenite` + `rustls`) on Linux.
- Implement Android WebSocket client over TLS with pinned certificate validation.
- Implement initial wire protocol handshake (`hello` / `welcome` / `auth_error`) with protocol version negotiation.
- Add periodic `ping` / `pong` heartbeats to detect stale or dropped TCP sockets.
- Implement client connection lifecycle state machine: Exponential backoff reconnection (1s, 2s, 4s, 8s, up to 30s max).
- Handle Wi-Fi dropouts, IP address changes, and daemon restarts seamlessly.

**Done when:** Toggling Wi-Fi off and on reconnects the phone automatically within seconds without requiring another QR scan.

---

### Phase 4: Android Control Deck UI & Action Pipeline
*Interactive dashboard, state management, and command feedback*

- Build Jetpack Compose dashboard featuring a responsive action tile grid.
- Implement live connection status banner (Searching, Connecting, Connected to Host, Reconnecting).
- Implement idempotent command dispatching with client-generated UUIDs (`command_id`).
- Add command acknowledgement handling (`result`), tactile haptic feedback, and visual error states.
- Support local layout persistence (save tile positions and action assignments).

**Done when:** Tapping a test tile on the Android screen dispatches an authenticated command and displays immediate visual & tactile acknowledgement.

---

### Phase 5: Native Linux Integrations, Metrics & Service Packaging
*Real desktop control, live telemetry, and systemd automation*

- **PipeWire Integration:** Control sink volume and toggle mute.
- **Application & Shortcut Launcher:** Launch configured allowlisted applications and trigger desktop shortcuts (strict allowlist, no arbitrary shell execution).
- **Live Telemetry:** Event-driven RAM metrics streaming to phone with high-memory warnings.
- **Desktop Service Installation:**
  - Create systemd user service (`deckd.service`).
  - Create native installer script (`packaging/install.sh`) to place binary in `~/.local/bin/`.
  - Validate auto-start on desktop login and crash recovery.

**Done when:** The deck replaces routine volume/app keyboard actions, streams real-time RAM metrics, and runs smoothly as a background systemd user service.


## 5. Desktop setup experience

The desktop should not need a full GUI. I'd provide a small CLI for installation and troubleshooting.

```
# Install the daemon and user service
./packaging/install.sh

# Check status
systemctl --user status deckd

# View daemon logs
journalctl --user -u deckd -f

# Restart after updating
systemctl --user restart deckd
```

The setup flow should be:

1. Install the daemon and service.
2. Start the daemon.
3. Open the pairing screen on the desktop using a CLI command or a minimal setup utility.
4. Scan the QR code with the Android app and approve pairing.
5. Confirm the phone shows `Connected`.

Use a separate command to remove the service and revoke paired devices. Uninstalling should not silently leave a running daemon or trusted credentials behind.

A systemd user service can look like this:

```
[Unit]
Description=Deck Linux Control Daemon
After=default.target

[Service]
ExecStart=%h/.local/share/deck/deckd
Restart=on-failure
RestartSec=3

[Install]
WantedBy=default.target
```

## 6. Performance requirements

Because low resource consumption is a core feature, measure it early.

| Metric             | Initial target                            |
| ------------------ | ----------------------------------------- |
| Daemon idle memory | Aim for under 20 MB RSS                   |
| Idle CPU           | Near zero without active monitoring       |
| Network traffic    | Heartbeats and event-driven updates only  |
| Reconnection       | Exponential backoff, capped at 30 seconds |
| AI runtime         | None running continuously                 |
| Privileges         | User account, no root by default          |

These are engineering targets, not guaranteed results. Measure actual memory and CPU use on your Arch installation, including the costs of TLS, mDNS, and monitoring.

Avoid polling all system metrics continuously. Subscribe to events where possible, and sample metrics at a modest interval only while the dashboard needs them.

## 7. Security requirements

Treat these as part of the initial connection milestone, not later polish.

- Never trust a device just because it appears on the local network.
- Expire one-time pairing tokens and require explicit approval.
- Authenticate every new connection.
- Validate every incoming command against an allowlist.
- Never expose an arbitrary shell execution endpoint.
- Require confirmation for destructive operations.
- Store private keys and tokens with restrictive permissions; use Android Keystore for phone-side secrets.
- Bind the daemon only to the LAN interfaces or a suitable local-network endpoint, not unrestricted public interfaces.

For microphone streaming later, use a separate audio stream with bounded buffering so a slow network doesn't consume unbounded memory.

## 8. Testing checklist

Before adding more features, verify these cases:

- Phone and laptop join the same Wi-Fi and discover each other.
- Pairing survives daemon and phone restarts.
- A different, unpaired phone cannot issue commands.
- Wi-Fi drops and recovers without requiring another QR scan.
- Laptop IP address changes and discovery finds the new endpoint.
- Guest Wi-Fi or client isolation produces a useful error.
- Daemon crashes and systemd restarts it.
- Phone disconnects without leaving stale server connections.
- Invalid or duplicated commands are rejected safely.
- Idle memory and CPU usage meet the measured targets.

## 9. Recommended order of work

I'd split the first implementation into four deliverables:

The implementation proceeds sequentially across the 5 defined phases:

1. **Phase 1: Daemon Foundation & Local Identity** — Rust skeleton, TOML config, unique persistent ID, signal handling.
2. **Phase 2: Network Discovery & QR Pairing Handshake** — mDNS daemon broadcasting, Android NSD scanner, short-lived QR pairing.
3. **Phase 3: Secure Transport & Resilient Reconnection** — TLS + WebSocket transport, heartbeat keepalive, exponential reconnect backoff.
4. **Phase 4: Android Control Deck UI & Action Pipeline** — Compose button grid, status banners, command dispatching & acknowledgement.
5. **Phase 5: Native Linux Integrations, Metrics & Service Packaging** — PipeWire volume/mute, app launching, live RAM telemetry, systemd user service.

Completing Phases 1 through 3 establishes an unbreakable network and security foundation before layering the UI and OS-level actions.

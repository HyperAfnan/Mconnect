# Implementation Plan — Linux Control Deck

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

## 4. Implementation milestones

## 01

Desktop daemon skeleton

Foundation · First milestone

- Create the Rust binary with Tokio.
- Load configuration from `~/.config/deck/config.toml`.
- Generate and persist a unique Linux device ID.
- Add structured logs and graceful shutdown.
- Run it manually from the terminal.

Done when: the daemon starts, reports its identity, and exits cleanly without root access.

## 02

Discovery and pairing

- Advertise `_deck._tcp.local.` from Linux.
- Discover the service using Android NSD.
- Display available machines in the app.
- Implement one-time QR pairing with expiry and explicit approval.
- Store trusted device credentials securely.

Done when: your phone finds your laptop without manually entering its IP address and can pair once.

## 03

Secure persistent connection

- Implement authenticated TLS and WebSocket transport.
- Add protocol version negotiation.
- Add ping/pong heartbeats and bounded reconnect backoff.
- Handle stale IP addresses and daemon restarts.
- Prevent duplicate connections and duplicate command execution.

Done when: disabling and re-enabling Wi-Fi reconnects the phone without another pairing scan.

## 04

Desktop service installation

- Install `deckd` to a stable path under `~/.local/bin/` or `~/.local/share/deck/`.
- Install a systemd user unit.
- Add commands for starting, stopping, and inspecting logs.
- Ensure configuration and credentials have appropriate permissions.
- Test automatic startup and crash recovery.

Done when: the daemon survives app closure, restarts after a crash, and starts with the desktop session.

## 05

Initial Android control deck

- Build the Compose dashboard.
- Display connection state and Linux machine name.
- Add configurable action tiles.
- Implement command acknowledgements and error feedback.
- Persist the button layout locally.

Done when: tapping a test tile on the phone triggers a visible, confirmed action on Linux.

## 06

Useful Linux actions

- Set volume and mute through PipeWire.
- Launch applications.
- Trigger configured shortcuts.
- Send live memory metrics to the phone.
- Show high-memory alerts and allow selected processes to be terminated safely.

Done when: the deck replaces several routine keyboard or mouse interactions.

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

A. Rust daemon + mDNS discovery + a manually testable connection endpoint.

B. Android discovery screen + QR pairing + authenticated connection.

C. systemd installation + reconnect logic + security and resource tests.

D. Customizable Compose button grid + first real Linux actions.

My recommendation is to complete A through C before building the full dashboard. Once reconnection, authentication, and background service behavior are reliable, adding controls becomes much easier.

The first concrete task is to create the repository and implement a tiny Rust daemon that advertises itself over mDNS, alongside an Android screen that lists discovered machines. No action execution yet. That gives you the first end-to-end proof that your old phone can reliably find your Arch laptop.

# MConnect Dux Modular Shell (DMS) Plugin

Desktop companion plugin for **MConnect** on [Dux Modular Shell](https://duxlabs.dev) (DMS / Quickshell on Wayland).

Connects the `mconnect` background daemon and your paired Android phone to your DankBar and Control Center.

MConnect pairs with the MConnect Android app and its own `mconnect` Linux daemon; it is distinct from KDE Connect/Valent plugins such as Phone Connect.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="../docs/assets/dms-expanded-dark.png">
    <img src="../docs/assets/dms-expanded-light.png" alt="Expanded MConnect panel in Dux Modular Shell Control Center" width="420">
  </picture>
</p>

## Features

- **DankBar widget:** Status indicator (connected, listening, pairing), optional device name, and quick toggles for virtual mic, desktop-audio recording to the phone, webcam, wireless ADB, and screen sharing.
- **Control Center tile:** Shows connected phone name and opens device controls.
- **Popout control deck:** Displays connection status and phone identity, virtual webcam and phone microphone state, audio bridge controls, desktop-audio recording to the phone, wireless ADB and screen-share controls, clipboard state, trusted-device list with revocation, and daemon restart.
- **In-shell QR pairing:** Runs `mconnect pair --qr-file` and displays the pairing QR modal until approved or cancelled.
- **State syncing:** Watches `$XDG_RUNTIME_DIR/mconnect-state.json` via `Quickshell.Io.FileView` and reloads the state when the file changes.

## Installation & Local Development

Install **MConnect** from the Dux plugin registry (listing is coming very soon). The steps below are for local development or a manual install.

### Requirements

- Dux Modular Shell (`dms >= 2.2.0`)
- `mconnect` daemon running as a `systemd --user` service (`mconnect.service`)

Install the daemon from the AUR (`mconnect-bin`), a GitHub Releases tarball, or from source using the [Linux daemon installation instructions](../README.md#1-linux-daemon-mconnect).

### Symlink & Hot-Reload

```bash
ln -sf "$(pwd)/dux-plugin" ~/.config/dms/plugins/mconnect
dms ipc call plugins reload mconnect
```

Check plugin status:

```bash
dms ipc call plugins status mconnect
dms ipc call plugins list
```

### Configuration

Open **DMS Settings -> Plugins -> MConnect** to toggle:
- Show device name in bar
- Hide widget when disconnected

## Distribution

Registry metadata lives at [`hyperafnan-mconnect.json`](hyperafnan-mconnect.json) for submission to [`duxlabs-dev/dux-plugin-registry`](https://github.com/duxlabs-dev/dux-plugin-registry). Offline tarballs (`mconnect-dux-plugin-<version>.tar.gz`) are also attached to GitHub Releases.

## License

GNU General Public License v3.0 only ([`../LICENSE`](../LICENSE)).

Review target: [duxlabs-dev/dux-plugin-registry#1352](https://github.com/duxlabs-dev/dux-plugin-registry/pull/1352), the MConnect DMS plugin submission.

Verdict: needs-changes.

The plugin adds a DMS bar and Control Center frontend for the MConnect Android app and Linux daemon. It invokes `mconnect` for pairing, device management, wireless ADB, screen sharing, camera, microphone, audio bridge, and recording, and invokes `systemctl --user restart mconnect.service`. It reads `$XDG_RUNTIME_DIR/mconnect-state.json` and requests a pairing QR image under `$XDG_RUNTIME_DIR`; it uses the user's privileges, with no direct plugin network calls or elevated privileges.

1. issue — `plugins/hyperafnan-mconnect.json`, line 0. The plugin manifest requires DMS `>=2.0.0` and imports DCommon widgets, but this registry entry omits `requires_dms`. Add `"requires_dms": ">=2.0.0"` to the registry entry.
2. issue — [dux-plugin/components/PairingModal.qml](./dux-plugin/components/PairingModal.qml#L106), line 106. The QR panel uses the hardcoded color `#ffffff`. Replace it with an appropriate `Theme` color token.
3. note — `plugins/hyperafnan-mconnect.json`, line 9. The registry description omits implemented wireless ADB, screen sharing, audio bridge, and desktop-audio recording controls. Expand it to cover these features; the current description is not inaccurate.
4. note — `plugins/hyperafnan-mconnect.json`, line 9. Phone status and Control Center presence overlap with Phone Connect (`plugins/dank-kdeconnect.json`). The PR describes MConnect as its own Android app and Linux daemon with different phone controls, providing the rationale for the overlap.
5. note — [dux-plugin/components/HardwareStatusCard.qml](./dux-plugin/components/HardwareStatusCard.qml#L45), line 45. Fixed pixel geometry remains, including 38-pixel rows. Replace remaining fixed geometry with `Theme` sizing tokens in a later release.

Checked every file under `dux-plugin/`, the registry entry, plugin manifest, PR body, and Phone Connect entry. The registry checkout had no `review/CONTEXT.md` or `review/dms` snapshot. DMS v2.2.1 reported the plugin loaded once and disabled on later checks, so component/API availability was not independently confirmed against DMS source.

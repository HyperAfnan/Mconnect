# Process Manager

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | Batch 11 (`#38`, `#45`, `#91`), 2026-12-26 |
| **Source of truth** | `linux/mconnect/src/actions/processes.rs`, `android/app/src/main/java/dev/desx/ui/ControlScreen.kt` |

Lists the top memory consumers on the desktop and lets the phone terminate one, with hard guards against killing the
system or the daemon itself.

## Scanner

`get_top_ram_processes(limit, total_ram_mb)`:

- Iterates `/proc/<pid>/`, skipping non-numeric entries and PID ≤ 2.
- Queries `sysconf(_SC_PAGESIZE)` once via `LazyLock<u64>` (falling back to `4096` if unavailable) so RSS is accurate on
  both 4 KB and 16 KB page kernels (e.g., Apple Silicon / ARM64).
- Reads `/proc/<pid>/statm` resident pages; `rss_mb = resident_pages.saturating_mul(page_size) / (1024 * 1024)`.
- Skips processes below **20 MB** to keep the payload small and the list useful.
- Reads `/proc/<pid>/comm` for the name.
- `percent = rss_mb / total_ram_mb × 100`, rounded to one decimal.
- Sorts descending by RSS and truncates to `limit` (10 for telemetry).

## Kill action

`process_kill { pid, force? }`:

- Strictly parses `pid` as a positive 32-bit signed integer (`1..=i32::MAX`), rejecting negative values (like `-1`), `0`,
  and overflows before calling `kill(2)`.
- Refuses `pid <= 2` ("Cannot terminate init or kernel tasks").
- Refuses its own PID ("Refusing to terminate mconnect daemon itself").
- Refuses names matching `CRITICAL_COMPONENTS` (case-insensitive): `systemd`, `mconnect`, `niri`, `sway`, `hyprland`,
  `kwin_wayland`, `gnome-shell`, `Xorg`, `Xwayland`, `waybar`, `dms`, `quickshell`, `pipewire`, `pipewire-pulse`,
  `wireplumber`, `pulseaudio`, `dbus-daemon`, `dbus-broker`, `polkitd`, `login`, `agetty`, `init`.
- Signals via direct non-blocking `libc::kill()` (`SIGTERM` by default, `SIGKILL` when `force` is true) with clear error
  messages for `ESRCH` ("process not found") and `EPERM` ("permission denied").
- Returns the daemon-side result; the phone hides the row on success.

## UI flow

1. Open `ControlScreen` → inline **High RAM tasks** card.
2. Each row shows name, PID, RSS, a proportional bar, and an **End** pill.
3. Tapping **End** opens `ConfirmEndTaskDialog` showing the process name, PID, and RAM usage before sending
   `SIGTERM`.
4. Confirming disables the button while the command is in flight and shows a snackbar with the daemon message.
5. Killed PIDs are filtered locally until the next telemetry tick, so the list does not flicker.

## Failure modes

| Symptom | Cause | Check |
|---|---|---|
| "Refusing to terminate critical system component" | Protected process name | Expected; pick another process |
| "kill failed for PID …: process not found" | Process exited before signal (`ESRCH`) | `ps -p <pid>` |
| "kill failed for PID …: permission denied" | Owned by another user (`EPERM`) | `ps -o user -p <pid>` |
| Process reappears | Supervisor/systemd restarted it | `systemctl status` |
| End button does nothing | Command timed out (10 s) | Snackbar message; daemon journal |
| List is empty | No process above 20 MB | `ps aux --sort=-rss` |

## Verification

```bash
# Compare the daemon's view with the host
ps aux --sort=-rss | head -12

# Watch the action
journalctl --user -u mconnect -f | grep -i terminating
```

## Related

- [`telemetry.md`](./telemetry.md)
- [`../security.md`](../security.md)
- [`../../protocol/v1.md`](../../protocol/v1.md)

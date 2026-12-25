# Process Manager

| | |
|---|---|
| **Audience** | Users, contributors |
| **Status** | Implemented |
| **Verified against** | `8d0bfe8`, 2026-12-26 |
| **Source of truth** | `linux/mconnect/src/actions/processes.rs`, `android/app/src/main/java/dev/desx/ui/sheets/SystemMetricsSheet.kt` |

Lists the top memory consumers on the desktop and lets the phone terminate one, with hard guards against killing the
system or the daemon itself.

## Scanner

`get_top_ram_processes(limit, total_ram_mb)`:

- Iterates `/proc/<pid>/`, skipping non-numeric entries and PID ≤ 2.
- Reads `/proc/<pid>/statm` resident pages; `rss_mb = pages × 4 KiB / 1024`.
- Skips processes below **20 MB** to keep the payload small and the list useful.
- Reads `/proc/<pid>/comm` for the name.
- `percent = rss_mb / total_ram_mb × 100`, rounded to one decimal.
- Sorts descending by RSS and truncates to `limit` (10 for telemetry).

## Kill action

`process_kill { pid, force? }`:

- Refuses `pid <= 2` ("Cannot terminate init or kernel tasks").
- Refuses its own PID ("Refusing to terminate mconnect daemon itself").
- Refuses names in `CRITICAL_COMPONENTS`: `systemd`, `mconnect`, `niri`, `sway`, `hyprland`, `waybar`, `pipewire`,
  `pipewire-pulse`, `wireplumber`, `dbus-daemon`, `dbus-broker`, `polkitd`, `login`, `agetty`, `init`.
- Sends `kill -15` by default, `-9` when `force` is true, using the system `kill` binary.
- Returns the daemon-side result; the phone hides the row on success.

## UI flow

1. RAM badge → `SystemMetricsSheet`.
2. Each row shows name, PID, RSS, percentage, and a bar.
3. **End** disables while the command is in flight and shows a snackbar with the daemon message.
4. Killed PIDs are filtered locally until the next telemetry tick, so the list does not flicker.

There is currently no confirmation dialog before termination; the action runs immediately on tap.

## Failure modes

| Symptom | Cause | Check |
|---|---|---|
| "Refusing to terminate critical system component" | Protected process name | Expected; pick another process |
| "kill failed for PID …" | Process exited, or permission denied | `ps -p <pid>` |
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

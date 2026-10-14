# RAM Tasks & Process Manager

## 📌 Overview
The **RAM Tasks & Process Manager** gives users direct visibility and control over memory-heavy applications on their Linux machine right from their phone. When host memory spikes or an application hangs, users can:
1. Tap the RAM metric chip on the phone to open the **High RAM Tasks** bottom sheet.
2. View the top 10 memory-consuming processes, their PIDs, absolute memory consumption (MB), and percentage of total system RAM.
3. Tap **"End Task"** to terminate a runaway process instantly.

---

## 🛡️ Safety Guards & Protected Processes

To prevent accidental system crashes or denial-of-service, `deckd` enforces strict kernel-level and name-level safety checks. The daemon will refuse to terminate:
- **Low PIDs & Init:** Any PID $\le 100$ or PID 1 (`systemd` / `init`).
- **Daemon Self-Protection:** The `deckd` binary and its child processes.
- **Display Servers & Wayland Compositors:** `Xorg`, `Hyprland`, `kwin`, `kwin_wayland`, `gnome-shell`, `sway`, `wayfire`, `weston`.
- **System Core Services:** `systemd`, `systemd-journald`, `systemd-logind`, `systemd-resolved`, `systemd-udevd`.
- **Audio Server Infrastructure:** `pipewire`, `wireplumber`, `pipewire-pulse`, `pulseaudio`.
- **IPC Brokers:** `dbus-daemon`, `dbus-broker`.

If a user or malicious payload attempts to terminate a protected process, the daemon aborts and returns an error: `Cannot kill protected critical system process '<name>' (PID <pid>)`.

---

## 🏗️ Architecture & Interaction Flow

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant App as Android Deck UI
    participant Daemon as Linux Daemon (deckd)
    participant Kernel as Linux Kernel (/proc)

    User->>App: Tap RAM Metric Header
    App->>Daemon: Send "get_top_ram_processes" command
    Daemon->>Kernel: Inspect /proc/[pid]/status & /proc/[pid]/cmdline
    Daemon->>Daemon: Sort processes by memory consumption (descending)
    Daemon-->>App: Return top processes [{ pid, name, memory_mb, memory_percent }]
    App->>User: Display High RAM Tasks Bottom Sheet
    User->>App: Tap "End Task" on runaway process (e.g. PID 20455)
    App->>App: Optimistically hide process from UI immediately
    App->>Daemon: Send "kill_process" { pid: 20455 }
    Daemon->>Daemon: Verify PID is not in protected safety allowlist
    Daemon->>Kernel: Send SIGTERM (fallback SIGKILL) via nix::sys::signal
    Daemon-->>App: Return success confirmation
```

---

## 🛠️ Implementation Details

### Linux Daemon (`linux/deckd/`)
- **`src/actions/processes.rs`:**
  - `get_top_ram_processes()`: Queries processes using `sysinfo`, filters out zero-memory kernel worker threads, sorts by resident memory, and returns the top 10 items.
  - `kill_process(pid)`: Validates PID against `is_critical_process()` and dispatches `signal::kill(Pid::from_raw(pid), Signal::SIGTERM)`. If the process fails to terminate within 100ms, it escalates to `Signal::SIGKILL`.
- **`src/actions/mod.rs` & `src/server.rs`:**
  - Robust parameter unnesting: correctly unwraps both `{ "pid": 1234 }` and nested `{ "params": { "pid": 1234 } }` payloads.

### Android Client (`android/app/`)
- **`dev.desx.ui.DeckScreen.kt`:**
  - `ModalBottomSheet`: Displays process items with distinct memory badges and a high-contrast red "End Task" button.
  - **Optimistic UI Updates:** Maintains a `killedPids` local state set. As soon as the user taps "End Task", the card animates out immediately without waiting for network round-trip latency.
- **`dev.desx.connection.DeckConnectionManager.kt`:**
  - `getTopRamProcesses()`: Executes command and parses JSON response into `List<ProcessInfo>`.
  - `killProcess(pid)`: Sends `kill_process` command to the daemon.

---

## 📡 Wire Protocol Messages

### 1. `get_top_ram_processes` (Client -> Server)
```json
{
  "type": "command",
  "id": "cmd-proc-1",
  "payload": {
    "action": "get_top_ram_processes"
  }
}
```

### Response:
```json
{
  "type": "result",
  "id": "cmd-proc-1",
  "payload": {
    "status": "success",
    "result": [
      { "pid": 202844, "name": "Discord", "memory_mb": 1124, "memory_percent": 7.1 },
      { "pid": 194512, "name": "chrome", "memory_mb": 948, "memory_percent": 6.0 },
      { "pid": 182310, "name": "rust-analyzer", "memory_mb": 812, "memory_percent": 5.1 }
    ]
  }
}
```

### 2. `kill_process` (Client -> Server)
```json
{
  "type": "command",
  "id": "cmd-kill-1",
  "payload": {
    "action": "kill_process",
    "params": {
      "pid": 202844
    }
  }
}
```

---

## ✅ Current Status
- **Status:** Complete & E2E Verified.
- Task listing and safe process termination work reliably with zero delay.

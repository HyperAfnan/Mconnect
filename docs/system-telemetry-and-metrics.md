# System Telemetry & Metrics Monitoring

## 📌 Overview
The **System Telemetry & Metrics Monitoring** subsystem provides continuous, real-time feedback on the health and resource utilization of the Arch Linux host. Without installing heavy monitoring stacks or web dashboards, the phone displays:
- **Live CPU Usage:** Real-time percentage across all CPU cores.
- **Live RAM Consumption:** Used RAM vs Total RAM in gigabytes, plus calculated utilization percentage.
- **Dynamic Color-Coding:** Real-time visual threshold warnings:
  - 🟢 **Normal (< 70%):** Standard subtle accent.
  - 🟡 **Warning (70% – 85%):** Amber warning tone.
  - 🔴 **Critical (> 85%):** Red highlight alerting to imminent memory exhaustion or thermal throttling.

---

## 🏗️ Architecture & Data Flow

```mermaid
flowchart LR
    A["Linux Kernel (/proc/stat, /proc/meminfo)"] --> B["deckd sysinfo Reader"]
    B -->|Every 1000ms| C["system_metrics Event Stream"]
    C -->|WebSocket JSON| D["Android DeckConnectionManager"]
    D -->|_liveMetrics StateFlow| E["Compose DeckScreen Header"]
    E --> F["Radial Gauges & Indicators"]
```

---

## 🛠️ Implementation Details

### Linux Daemon (`linux/deckd/`)
- **`src/actions/metrics.rs`:**
  - Employs the `sysinfo` crate configured for minimal resource consumption:
    - Only refreshes CPU and Memory subsystems, avoiding expensive full-disk and network interface rescans.
    - Consumes < 0.5% CPU and < 2MB RSS during active sampling.
  - Generates `SystemMetricsData`:
    ```rust
    pub struct SystemMetricsData {
        pub cpu_percent: f32,
        pub ram_used_mb: u64,
        pub ram_total_mb: u64,
        pub ram_percent: f32,
    }
    ```
- **`src/server.rs`:**
  - Hosts a background Tokio interval timer (`tokio::time::interval(Duration::from_millis(1000))`).
  - Broadcasts the metrics event to all actively connected and authenticated Android clients.

### Android Client (`android/app/`)
- **`dev.desx.model.Protocol.kt`:**
  - Encapsulates `SystemMetricsData`:
    ```kotlin
    @Serializable
    data class SystemMetricsData(
        val cpu_percent: Float,
        val ram_used_mb: Long,
        val ram_total_mb: Long,
        val ram_percent: Float
    )
    ```
- **`dev.desx.ui.DeckScreen.kt`:**
  - Collects `_liveMetrics` StateFlow.
  - Renders compact top-app-bar gauges and chips showing:
    - `CPU: XX%`
    - `RAM: X.X / XX.X GB (XX%)`
  - Tapping the RAM indicator opens the **RAM Process Manager** bottom sheet.

---

## 📡 Wire Protocol Message

### Broadcast Event: `system_metrics`
```json
{
  "type": "event",
  "payload": {
    "event_type": "system_metrics",
    "data": {
      "cpu_percent": 14.8,
      "ram_used_mb": 8192,
      "ram_total_mb": 15872,
      "ram_percent": 51.6
    }
  }
}
```

---

## ✅ Current Status
- **Status:** Complete & E2E Verified.
- Updates cleanly at 1Hz with minimal battery and network impact.

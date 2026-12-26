#![allow(clippy::collapsible_if)]

use serde::{Deserialize, Serialize};
use std::fs;
use std::time::Duration;
use crate::channels::StateWatchers;
use crate::protocol::WireMessage;
use tokio::sync::broadcast;

use super::processes::{get_top_ram_processes, ProcessTask};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SystemMetrics {
    pub ram_total_mb: u64,
    pub ram_used_mb: u64,
    pub ram_percent: f32,
    pub high_memory_warning: bool,
    #[serde(default)]
    pub tasks: Vec<ProcessTask>,
}

pub fn read_ram_metrics() -> Option<SystemMetrics> {
    let content = fs::read_to_string("/proc/meminfo").ok()?;
    let mut total_kb = 0u64;
    let mut avail_kb = 0u64;

    for line in content.lines() {
        if line.starts_with("MemTotal:") {
            total_kb = parse_meminfo_val(line);
        } else if line.starts_with("MemAvailable:") {
            avail_kb = parse_meminfo_val(line);
        }
    }

    if total_kb == 0 {
        return None;
    }

    let used_kb = total_kb.saturating_sub(avail_kb);
    let ram_total_mb = total_kb / 1024;
    let ram_used_mb = used_kb / 1024;
    let ram_percent = (used_kb as f32 / total_kb as f32) * 100.0;
    let high_memory_warning = ram_percent > 90.0;

    let tasks = get_top_ram_processes(10, ram_total_mb);

    Some(SystemMetrics {
        ram_total_mb,
        ram_used_mb,
        ram_percent: (ram_percent * 10.0).round() / 10.0,
        high_memory_warning,
        tasks,
    })
}

fn parse_meminfo_val(line: &str) -> u64 {
    line.split_whitespace()
        .nth(1)
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(0)
}

pub async fn run_metrics_broadcaster(
    event_tx: broadcast::Sender<WireMessage>,
    state_watch: StateWatchers,
) {
    super::discord::set_event_broadcaster(event_tx.clone()).await;
    super::camera::set_state_watcher(state_watch.clone()).await;
    let mut interval = tokio::time::interval(Duration::from_secs(3));
    loop {
        interval.tick().await;

        // Only poll host metrics when at least one authenticated client is subscribed
        if state_watch.has_subscribers() || event_tx.receiver_count() > 0 {
            if let Some(metrics) = read_ram_metrics() {
                state_watch.publish_metrics(metrics);
            }

            let mut discord = super::discord::detect_discord_state().await;
            if super::discord::reconcile_state(discord.in_vc).await {
                discord = super::discord::detect_discord_state().await;
            }
            state_watch.publish_discord(discord);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_ram_metrics_reading() {
        let metrics = read_ram_metrics();
        assert!(metrics.is_some());
        let m = metrics.unwrap();
        assert!(m.ram_total_mb > 0);
        assert!(m.ram_percent >= 0.0 && m.ram_percent <= 100.0);
    }
}

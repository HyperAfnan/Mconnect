use tokio::sync::{broadcast, watch};

use crate::actions::audio_bridge::AudioBridgeState;
use crate::actions::audio_router::AudioRoutingStatus;
use crate::actions::camera::CameraState;
use crate::actions::discord::DiscordState;
use crate::actions::metrics::SystemMetrics;
use crate::actions::obs::ObsState;
use crate::actions::screen_share::ScreenShareState;
use crate::actions::wireless_adb::WirelessAdbState;
use crate::protocol::WireMessage;

fn wrap_event<T: serde::Serialize>(event_type: &str, data: &T) -> WireMessage {
    WireMessage {
        msg_type: "event".to_string(),
        id: None,
        payload: Some(serde_json::json!({
            "event_type": event_type,
            "data": data,
        })),
    }
}

/// Coalesced `tokio::sync::watch` channels for continuous daemon state snapshots.
///
/// Discrete one-shot events (`notification_*`, `clipboard_update`, `discord_recording_chunk`,
/// `mic_set_enabled`, `camera_set_enabled`, `adb_wireless_set_enabled`) stay on the
/// separate `broadcast::Sender<WireMessage>` so high-frequency state updates can never
/// evict discrete events from the ring buffer.
#[derive(Clone, Debug)]
pub struct StateWatchers {
    metrics: watch::Sender<Option<SystemMetrics>>,
    obs: watch::Sender<Option<ObsState>>,
    discord: watch::Sender<Option<DiscordState>>,
    audio_routing: watch::Sender<Option<AudioRoutingStatus>>,
    audio_bridge: watch::Sender<Option<AudioBridgeState>>,
    camera: watch::Sender<Option<CameraState>>,
    screen_share: watch::Sender<Option<ScreenShareState>>,
    wireless_adb: watch::Sender<Option<WirelessAdbState>>,
}

impl Default for StateWatchers {
    fn default() -> Self {
        Self::new()
    }
}

impl StateWatchers {
    pub fn new() -> Self {
        Self {
            metrics: watch::channel(None).0,
            obs: watch::channel(None).0,
            discord: watch::channel(None).0,
            audio_routing: watch::channel(None).0,
            audio_bridge: watch::channel(None).0,
            camera: watch::channel(None).0,
            screen_share: watch::channel(None).0,
            wireless_adb: watch::channel(None).0,
        }
    }

    pub fn has_subscribers(&self) -> bool {
        self.metrics.receiver_count() > 0
            || self.obs.receiver_count() > 0
            || self.discord.receiver_count() > 0
            || self.audio_routing.receiver_count() > 0
            || self.audio_bridge.receiver_count() > 0
            || self.camera.receiver_count() > 0
            || self.screen_share.receiver_count() > 0
            || self.wireless_adb.receiver_count() > 0
    }

    pub fn publish_metrics(&self, state: SystemMetrics) {
        self.metrics.send_replace(Some(state));
    }

    pub fn publish_obs(&self, state: ObsState) {
        self.obs.send_if_modified(|cur| {
            if cur.as_ref() != Some(&state) {
                *cur = Some(state);
                true
            } else {
                false
            }
        });
    }

    pub fn publish_discord(&self, state: DiscordState) {
        self.discord.send_if_modified(|cur| {
            if cur.as_ref() != Some(&state) {
                *cur = Some(state);
                true
            } else {
                false
            }
        });
    }

    pub fn publish_audio_routing(&self, state: AudioRoutingStatus) {
        self.audio_routing.send_if_modified(|cur| {
            if cur.as_ref() != Some(&state) {
                *cur = Some(state);
                true
            } else {
                false
            }
        });
    }

    pub fn publish_audio_bridge(&self, state: AudioBridgeState) {
        self.audio_bridge.send_if_modified(|cur| {
            if cur.as_ref() != Some(&state) {
                *cur = Some(state);
                true
            } else {
                false
            }
        });
    }

    pub fn publish_camera(&self, state: CameraState) {
        self.camera.send_if_modified(|cur| {
            if cur.as_ref() != Some(&state) {
                *cur = Some(state);
                true
            } else {
                false
            }
        });
    }

    pub fn publish_screen_share(&self, state: ScreenShareState) {
        self.screen_share.send_if_modified(|cur| {
            if cur.as_ref() != Some(&state) {
                *cur = Some(state);
                true
            } else {
                false
            }
        });
    }

    pub fn publish_wireless_adb(&self, state: WirelessAdbState) {
        self.wireless_adb.send_if_modified(|cur| {
            if cur.as_ref() != Some(&state) {
                *cur = Some(state);
                true
            } else {
                false
            }
        });
    }

    pub fn subscribe(&self) -> StateWatchReceivers {
        let mut rxs = StateWatchReceivers {
            metrics: self.metrics.subscribe(),
            obs: self.obs.subscribe(),
            discord: self.discord.subscribe(),
            audio_routing: self.audio_routing.subscribe(),
            audio_bridge: self.audio_bridge.subscribe(),
            camera: self.camera.subscribe(),
            screen_share: self.screen_share.subscribe(),
            wireless_adb: self.wireless_adb.subscribe(),
        };
        rxs.mark_all_seen();
        rxs
    }

    /// Returns wire `event` messages for every state channel that currently holds a snapshot.
    /// Used on post-auth connect and after `broadcast::error::RecvError::Lagged`.
    #[cfg(test)]
    pub fn snapshot_events(&self) -> Vec<WireMessage> {
        let mut events = Vec::with_capacity(7);
        if let Some(ref m) = *self.metrics.borrow() {
            events.push(wrap_event("system_metrics", m));
        }
        if let Some(ref s) = *self.obs.borrow() {
            events.push(wrap_event("obs_state", s));
        }
        if let Some(ref s) = *self.discord.borrow() {
            events.push(wrap_event("discord_vc_state", s));
        }
        if let Some(ref s) = *self.audio_routing.borrow() {
            events.push(wrap_event("audio_routing_state", s));
        }
        if let Some(ref s) = *self.audio_bridge.borrow() {
            events.push(wrap_event("audio_bridge_state", s));
        }
        if let Some(ref s) = *self.camera.borrow() {
            events.push(wrap_event("camera_state", s));
        }
        if let Some(ref s) = *self.screen_share.borrow() {
            events.push(wrap_event("screen_share_state", s));
        }
        if let Some(ref s) = *self.wireless_adb.borrow() {
            events.push(wrap_event("adb_wireless_state", s));
        }
        events
    }
}

pub struct StateWatchReceivers {
    metrics: watch::Receiver<Option<SystemMetrics>>,
    obs: watch::Receiver<Option<ObsState>>,
    discord: watch::Receiver<Option<DiscordState>>,
    audio_routing: watch::Receiver<Option<AudioRoutingStatus>>,
    audio_bridge: watch::Receiver<Option<AudioBridgeState>>,
    camera: watch::Receiver<Option<CameraState>>,
    screen_share: watch::Receiver<Option<ScreenShareState>>,
    wireless_adb: watch::Receiver<Option<WirelessAdbState>>,
}

impl StateWatchReceivers {
    pub fn mark_all_seen(&mut self) {
        let _ = self.metrics.borrow_and_update();
        let _ = self.obs.borrow_and_update();
        let _ = self.discord.borrow_and_update();
        let _ = self.audio_routing.borrow_and_update();
        let _ = self.audio_bridge.borrow_and_update();
        let _ = self.camera.borrow_and_update();
        let _ = self.screen_share.borrow_and_update();
        let _ = self.wireless_adb.borrow_and_update();
    }

    pub fn snapshot_and_mark_seen(&mut self) -> Vec<WireMessage> {
        let mut events = Vec::with_capacity(7);
        if let Some(ref m) = *self.metrics.borrow_and_update() {
            events.push(wrap_event("system_metrics", m));
        }
        if let Some(ref s) = *self.obs.borrow_and_update() {
            events.push(wrap_event("obs_state", s));
        }
        if let Some(ref s) = *self.discord.borrow_and_update() {
            events.push(wrap_event("discord_vc_state", s));
        }
        if let Some(ref s) = *self.audio_routing.borrow_and_update() {
            events.push(wrap_event("audio_routing_state", s));
        }
        if let Some(ref s) = *self.audio_bridge.borrow_and_update() {
            events.push(wrap_event("audio_bridge_state", s));
        }
        if let Some(ref s) = *self.camera.borrow_and_update() {
            events.push(wrap_event("camera_state", s));
        }
        if let Some(ref s) = *self.screen_share.borrow_and_update() {
            events.push(wrap_event("screen_share_state", s));
        }
        if let Some(ref s) = *self.wireless_adb.borrow_and_update() {
            events.push(wrap_event("adb_wireless_state", s));
        }
        events
    }

    /// Waits for the next state snapshot update across any watched channel.
    /// Returns `None` only when all senders have been dropped (shutdown).
    pub async fn next_event(&mut self) -> Option<WireMessage> {
        loop {
            tokio::select! {
                res = self.metrics.changed() => {
                    if res.is_err() {
                        return None;
                    }
                    if let Some(ref m) = *self.metrics.borrow_and_update() {
                        return Some(wrap_event("system_metrics", m));
                    }
                }
                res = self.obs.changed() => {
                    if res.is_err() {
                        return None;
                    }
                    if let Some(ref s) = *self.obs.borrow_and_update() {
                        return Some(wrap_event("obs_state", s));
                    }
                }
                res = self.discord.changed() => {
                    if res.is_err() {
                        return None;
                    }
                    if let Some(ref s) = *self.discord.borrow_and_update() {
                        return Some(wrap_event("discord_vc_state", s));
                    }
                }
                res = self.audio_routing.changed() => {
                    if res.is_err() {
                        return None;
                    }
                    if let Some(ref s) = *self.audio_routing.borrow_and_update() {
                        return Some(wrap_event("audio_routing_state", s));
                    }
                }
                res = self.audio_bridge.changed() => {
                    if res.is_err() {
                        return None;
                    }
                    if let Some(ref s) = *self.audio_bridge.borrow_and_update() {
                        return Some(wrap_event("audio_bridge_state", s));
                    }
                }
                res = self.camera.changed() => {
                    if res.is_err() {
                        return None;
                    }
                    if let Some(ref s) = *self.camera.borrow_and_update() {
                        return Some(wrap_event("camera_state", s));
                    }
                }
                res = self.screen_share.changed() => {
                    if res.is_err() {
                        return None;
                    }
                    if let Some(ref s) = *self.screen_share.borrow_and_update() {
                        return Some(wrap_event("screen_share_state", s));
                    }
                }
                res = self.wireless_adb.changed() => {
                    if res.is_err() {
                        return None;
                    }
                    if let Some(ref s) = *self.wireless_adb.borrow_and_update() {
                        return Some(wrap_event("adb_wireless_state", s));
                    }
                }
            }
        }
    }
}

#[derive(Clone)]
pub struct DaemonChannels {
    pub event_tx: broadcast::Sender<WireMessage>,
    pub disconnect_tx: broadcast::Sender<String>,
    pub state_watch: StateWatchers,
}

impl Default for DaemonChannels {
    fn default() -> Self {
        Self::new()
    }
}

impl DaemonChannels {
    pub fn new() -> Self {
        let (event_tx, _) = broadcast::channel(64);
        let (disconnect_tx, _) = broadcast::channel(16);
        Self {
            event_tx,
            disconnect_tx,
            state_watch: StateWatchers::new(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn test_state_watchers_coalesce_and_snapshot() {
        let watchers = StateWatchers::new();
        assert!(!watchers.has_subscribers());
        assert!(watchers.snapshot_events().is_empty());

        let mut rx = watchers.subscribe();
        assert!(watchers.has_subscribers());

        watchers.publish_obs(ObsState {
            is_running: true,
            current_scene: Some("Scene 1".to_string()),
            ..Default::default()
        });
        watchers.publish_obs(ObsState {
            is_running: true,
            current_scene: Some("Scene 2".to_string()),
            ..Default::default()
        });

        let evt = rx.next_event().await.expect("expected coalesced obs event");
        assert_eq!(evt.payload.as_ref().unwrap()["event_type"], "obs_state");
        assert_eq!(
            evt.payload.as_ref().unwrap()["data"]["current_scene"],
            "Scene 2"
        );

        let snap = watchers.snapshot_events();
        assert_eq!(snap.len(), 1);
        assert_eq!(snap[0].payload.as_ref().unwrap()["event_type"], "obs_state");
    }
}

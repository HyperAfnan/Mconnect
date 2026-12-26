pub mod apps;
pub mod audio;
pub mod audio_bridge;
pub mod audio_router;
pub mod camera;
pub mod clipboard;
pub mod clipboard_image;
pub mod context;
pub mod discord;
pub mod jitter_buffer;
pub mod metrics;
pub mod notifications;
pub mod obs;
pub mod pipewire_monitor;
pub mod processes;
pub mod screen_share;
pub mod wireless_adb;

use std::net::IpAddr;
use std::sync::Arc;
use tracing::{info, warn};

use crate::app_state::AppState;

#[cfg(test)]
pub async fn execute_action(
    app: &Arc<AppState>,
    action: &str,
    params: &serde_json::Value,
) -> Result<String, String> {
    execute_action_for_peer(app, action, params, None).await
}

pub async fn execute_action_for_peer(
    app: &Arc<AppState>,
    action: &str,
    params: &serde_json::Value,
    peer_ip: Option<IpAddr>,
) -> Result<String, String> {
    info!(action = %action, "Dispatching system action");

    match action {
        "audio_volume_up" => audio::change_volume(true).await,
        "audio_volume_down" => audio::change_volume(false).await,
        "audio_mute_toggle" => audio::toggle_mute().await,
        "app_launch_browser" => apps::launch_browser().await,
        "app_launch_terminal" => apps::launch_terminal().await,
        "system_lock" => apps::lock_session().await,
        "process_kill" => processes::kill_process(params).await,
        "obs_set_scene" => {
            let scene = params
                .get("scene")
                .or_else(|| params.get("params").and_then(|p| p.get("scene")))
                .and_then(|v| v.as_str())
                .ok_or_else(|| "Missing 'scene' parameter".to_string())?;
            app.obs.set_current_scene(scene).await
        }
        "obs_toggle_record" => app.obs.toggle_record().await,
        "obs_toggle_virtual_cam" => app.obs.toggle_virtual_cam().await,
        "obs_toggle_source" => {
            let scene = params
                .get("scene")
                .or_else(|| params.get("params").and_then(|p| p.get("scene")))
                .and_then(|v| v.as_str())
                .ok_or_else(|| "Missing 'scene' parameter".to_string())?;
            let item_id = params
                .get("item_id")
                .or_else(|| params.get("params").and_then(|p| p.get("item_id")))
                .and_then(|v| v.as_i64())
                .ok_or_else(|| "Missing 'item_id' parameter".to_string())?;
            let enabled = params
                .get("enabled")
                .or_else(|| params.get("params").and_then(|p| p.get("enabled")))
                .and_then(|v| v.as_bool())
                .unwrap_or(true);
            app.obs.toggle_source(scene, item_id, enabled).await
        }
        "obs_toggle_window" => obs::toggle_obs_window().await,
        "discord_record_toggle" => app.discord.toggle_vc_record(&app.runtime).await,
        "discord_record_start" => app.discord.start_vc_record(&app.runtime).await,
        "discord_record_stop" => app.discord.stop_vc_record(&app.runtime).await,
        "discord_mic_toggle" => app.discord.toggle_phone_mic(&app.runtime).await,
        "discord_mic_start" => app.discord.start_phone_mic(&app.runtime).await,
        "discord_mic_stop" => app.discord.stop_phone_mic(&app.runtime).await,
        "discord_chunk_ack" => app.discord.handle_chunk_ack(params).await,
        "audio_auto_route_toggle" => app.audio_router.toggle_auto_route(params, &app.runtime).await,
        "audio_route_bluetooth_now" | "audio_route_device_now" => {
            app.audio_router.route_to_target_device_now(&app.runtime).await
        }
        "audio_auto_route_get_state" => app.audio_router.get_auto_route_state(&app.runtime).await,
        "audio_bridge_start" => app.audio_bridge.start_manual(params).await,
        "audio_bridge_stop" => app.audio_bridge.stop_manual().await,
        "audio_bridge_set_mode" => app.audio_bridge.set_mode(params).await,
        "audio_bridge_get_state" => {
            let state = app.audio_bridge.get_state().await;
            serde_json::to_string(&state).map_err(|e| format!("Failed to serialize state: {e}"))
        }
        "phone_audio_device_state" => app.audio_bridge.handle_phone_device_state(params).await,
        "camera_start" => app.camera.start_camera(params, &app.runtime).await,
        "camera_stop" => app.camera.stop_camera(&app.runtime).await,
        "camera_set_control" => app.camera.set_camera_control(params).await,
        "camera_get_state" => app.camera.get_camera_state().await,
        "notification_post" => app.notifications.post_notification(params).await,
        "notification_remove" => app.notifications.remove_notification(params).await,
        "clipboard_set" => {
            app.clipboard
                .set_clipboard_with_limit(
                    params,
                    clipboard::DEFAULT_MAX_CLIPBOARD_BYTES,
                    &app.runtime,
                )
                .await
        }
        "clipboard_get" => app.clipboard.get_clipboard().await,
        "adb_wireless_connect" => {
            let ip = peer_ip.ok_or_else(|| "Wireless ADB requires an authenticated peer IP".to_string())?;
            app.wireless_adb.connect_for_peer(ip, &app.runtime).await
        }
        "adb_wireless_disconnect" => {
            let ip = peer_ip.ok_or_else(|| "Wireless ADB requires an authenticated peer IP".to_string())?;
            app.wireless_adb.disconnect_for_peer(ip, &app.runtime).await
        }
        "adb_wireless_get_state" => {
            let state = app.wireless_adb.get_state(peer_ip, &app.runtime).await;
            serde_json::to_string(&state).map_err(|e| format!("Failed to serialize state: {e}"))
        }
        "adb_wireless_report" => app.wireless_adb.handle_report(params, &app.runtime).await,
        "adb_wireless_pair" => {
            let ip = peer_ip.ok_or_else(|| "Wireless ADB pairing requires an authenticated peer IP".to_string())?;
            let code = params
                .get("pairing_code")
                .or_else(|| params.get("params").and_then(|p| p.get("pairing_code")))
                .and_then(|v| v.as_str())
                .ok_or_else(|| "Missing 'pairing_code' parameter".to_string())?;
            app.wireless_adb.pair_for_peer(ip, code, &app.runtime).await
        }
        "screen_share_start" => {
            let ip = peer_ip.ok_or_else(|| "Screen sharing requires an authenticated peer IP".to_string())?;
            app.screen_share
                .start_for_peer(ip, params, false, &app.wireless_adb, &app.runtime)
                .await
        }
        "screen_share_stop" => {
            app.screen_share
                .stop_and_disable_adb(peer_ip, &app.wireless_adb, &app.runtime)
                .await
        }
        "screen_share_get_state" => {
            let state = app.screen_share.get_state().await;
            serde_json::to_string(&state).map_err(|e| format!("Failed to serialize state: {e}"))
        }
        unknown => {
            warn!(action = %unknown, "Unknown or disallowed action received");
            Err(format!("Action '{}' is not recognized or not allowlisted", unknown))
        }
    }
}

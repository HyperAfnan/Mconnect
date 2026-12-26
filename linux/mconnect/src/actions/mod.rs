pub mod apps;
pub mod audio;
pub mod audio_router;
pub mod camera;
pub mod clipboard;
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
use tracing::{info, warn};

#[cfg(test)]
pub async fn execute_action(action: &str, params: &serde_json::Value) -> Result<String, String> {
    execute_action_for_peer(action, params, None).await
}

pub async fn execute_action_for_peer(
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
            obs::set_current_scene(scene).await
        }
        "obs_toggle_record" => obs::toggle_record().await,
        "obs_toggle_virtual_cam" => obs::toggle_virtual_cam().await,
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
            obs::toggle_source(scene, item_id, enabled).await
        }
        "obs_toggle_window" => obs::toggle_obs_window().await,
        "discord_record_toggle" => discord::toggle_vc_record().await,
        "discord_record_start" => discord::start_vc_record().await,
        "discord_record_stop" => discord::stop_vc_record().await,
        "discord_mic_toggle" => discord::toggle_phone_mic().await,
        "discord_mic_start" => discord::start_phone_mic().await,
        "discord_mic_stop" => discord::stop_phone_mic().await,
        "discord_chunk_ack" => discord::handle_chunk_ack(params).await,
        "audio_auto_route_toggle" => audio_router::toggle_auto_route(params).await,
        "audio_route_bluetooth_now" | "audio_route_device_now" => {
            audio_router::route_to_target_device_now().await
        }
        "audio_auto_route_get_state" => audio_router::get_auto_route_state().await,
        "camera_start" => camera::start_camera(params).await,
        "camera_stop" => camera::stop_camera().await,
        "camera_set_control" => camera::set_camera_control(params).await,
        "camera_get_state" => camera::get_camera_state().await,
        "notification_post" => notifications::post_notification(params).await,
        "notification_remove" => notifications::remove_notification(params).await,
        "clipboard_set" => clipboard::set_clipboard(params).await,
        "clipboard_get" => clipboard::get_clipboard().await,
        "adb_wireless_connect" => {
            let ip = peer_ip.ok_or_else(|| "Wireless ADB requires an authenticated peer IP".to_string())?;
            wireless_adb::connect_for_peer(ip).await
        }
        "adb_wireless_disconnect" => {
            let ip = peer_ip.ok_or_else(|| "Wireless ADB requires an authenticated peer IP".to_string())?;
            wireless_adb::disconnect_for_peer(ip).await
        }
        "adb_wireless_get_state" => {
            let state = wireless_adb::get_state(peer_ip).await;
            serde_json::to_string(&state).map_err(|e| format!("Failed to serialize state: {e}"))
        }
        "adb_wireless_report" => wireless_adb::handle_report(params).await,
        "adb_wireless_pair" => {
            let ip = peer_ip.ok_or_else(|| "Wireless ADB pairing requires an authenticated peer IP".to_string())?;
            let code = params
                .get("pairing_code")
                .or_else(|| params.get("params").and_then(|p| p.get("pairing_code")))
                .and_then(|v| v.as_str())
                .ok_or_else(|| "Missing 'pairing_code' parameter".to_string())?;
            wireless_adb::pair_for_peer(ip, code).await
        }
        "screen_share_start" => {
            let ip = peer_ip.ok_or_else(|| "Screen sharing requires an authenticated peer IP".to_string())?;
            screen_share::start_for_peer(ip, params, false).await
        }
        "screen_share_stop" => screen_share::stop_and_disable_adb(peer_ip).await,
        "screen_share_get_state" => {
            let state = screen_share::get_state().await;
            serde_json::to_string(&state).map_err(|e| format!("Failed to serialize state: {e}"))
        }
        unknown => {
            warn!(action = %unknown, "Unknown or disallowed action received");
            Err(format!("Action '{}' is not recognized or not allowlisted", unknown))
        }
    }
}

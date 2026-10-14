pub mod apps;
pub mod audio;
pub mod metrics;
pub mod processes;

use tracing::{info, warn};

pub async fn execute_action(action: &str, params: &serde_json::Value) -> Result<String, String> {
    info!(action = %action, "Dispatching system action");

    match action {
        "audio_volume_up" => audio::change_volume(true).await,
        "audio_volume_down" => audio::change_volume(false).await,
        "audio_mute_toggle" => audio::toggle_mute().await,
        "app_launch_browser" => apps::launch_browser().await,
        "app_launch_terminal" => apps::launch_terminal().await,
        "system_lock" => apps::lock_session().await,
        "process_kill" => processes::kill_process(params).await,
        unknown => {
            warn!(action = %unknown, "Unknown or disallowed action received");
            Err(format!("Action '{}' is not recognized or not allowlisted", unknown))
        }
    }
}

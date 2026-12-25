#![allow(clippy::collapsible_if)]

use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use std::process::Command;
use tokio_tungstenite::connect_async;
use tokio_tungstenite::tungstenite::Message;
use tracing::{info, warn};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
pub struct ObsSourceItem {
    pub id: i64,
    pub name: String,
    pub enabled: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Default)]
pub struct ObsState {
    pub is_running: bool,
    pub current_scene: Option<String>,
    pub scenes: Vec<String>,
    pub sources: Vec<ObsSourceItem>,
    pub is_recording: bool,
    pub is_virtual_cam: bool,
}

pub fn is_obs_running() -> bool {
    let proc_dir = match std::fs::read_dir("/proc") {
        Ok(d) => d,
        Err(_) => return false,
    };

    for entry in proc_dir.flatten() {
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        if !name_str.chars().all(|c| c.is_ascii_digit()) {
            continue;
        }

        let comm_path = entry.path().join("comm");
        if let Ok(comm) = std::fs::read_to_string(&comm_path) {
            if comm.trim() == "obs" {
                return true;
            }
        }
    }
    false
}

const OBS_WS_URL: &str = "ws://127.0.0.1:4455";

/// Connects to OBS-WebSocket v5 and identifies
async fn connect_obs_ws() -> Result<tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>, String> {
    let (mut ws, _) = connect_async(OBS_WS_URL)
        .await
        .map_err(|e| format!("Could not connect to OBS WebSocket ({}): {}", OBS_WS_URL, e))?;

    // Wait for Hello (op: 0)
    let hello_msg = match ws.next().await {
        Some(Ok(Message::Text(t))) => t,
        _ => return Err("Did not receive Hello from OBS".to_string()),
    };

    let hello_val: serde_json::Value = serde_json::from_str(&hello_msg)
        .map_err(|e| format!("Invalid Hello JSON from OBS: {}", e))?;

    if hello_val["op"].as_i64() != Some(0) {
        return Err("Unexpected first message op from OBS".to_string());
    }

    // Send Identify (op: 1)
    let identify = serde_json::json!({
        "op": 1,
        "d": {
            "rpcVersion": 1
        }
    });

    ws.send(Message::Text(identify.to_string().into()))
        .await
        .map_err(|e| format!("Failed to send Identify to OBS: {}", e))?;

    // Wait for Identified (op: 2)
    match ws.next().await {
        Some(Ok(Message::Text(t))) => {
            let val: serde_json::Value = serde_json::from_str(&t).unwrap_or_default();
            if val["op"].as_i64() != Some(2) {
                return Err(format!("OBS authentication/identify rejected: {}", t));
            }
        }
        _ => return Err("Did not receive Identified from OBS".to_string()),
    }

    Ok(ws)
}

/// Send request (op: 6) to OBS and wait for response (op: 7)
async fn send_obs_request(
    ws: &mut tokio_tungstenite::WebSocketStream<tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>>,
    req_type: &str,
    req_id: &str,
    req_data: Option<serde_json::Value>,
) -> Result<serde_json::Value, String> {
    let mut d = serde_json::json!({
        "requestType": req_type,
        "requestId": req_id
    });

    if let Some(data) = req_data {
        d["requestData"] = data;
    }

    let req = serde_json::json!({
        "op": 6,
        "d": d
    });

    ws.send(Message::Text(req.to_string().into()))
        .await
        .map_err(|e| format!("Failed to send request '{}' to OBS: {}", req_type, e))?;

    // Read until we get op 7 matching req_id
    while let Some(msg_res) = ws.next().await {
        if let Ok(Message::Text(t)) = msg_res {
            if let Ok(val) = serde_json::from_str::<serde_json::Value>(&t) {
                if val["op"].as_i64() == Some(7) && val["d"]["requestId"].as_str() == Some(req_id) {
                    if val["d"]["requestStatus"]["result"].as_bool() == Some(true) {
                        return Ok(val["d"]["responseData"].clone());
                    } else {
                        let err_comment = val["d"]["requestStatus"]["comment"]
                            .as_str()
                            .unwrap_or("Request failed");
                        return Err(err_comment.to_string());
                    }
                }
            }
        }
    }

    Err("Connection closed before response received".to_string())
}

/// Queries current OBS state (scenes, recording, virtual cam)
pub async fn query_obs_state() -> ObsState {
    if !is_obs_running() {
        return ObsState::default();
    }

    let mut ws = match connect_obs_ws().await {
        Ok(w) => w,
        Err(e) => {
            warn!("OBS process detected, but WebSocket unreachable: {}", e);
            return ObsState {
                is_running: true,
                current_scene: None,
                scenes: Vec::new(),
                sources: Vec::new(),
                is_recording: false,
                is_virtual_cam: false,
            };
        }
    };

    let mut state = ObsState {
        is_running: true,
        ..Default::default()
    };

    // 1. GetSceneList
    if let Ok(resp) = send_obs_request(&mut ws, "GetSceneList", "req-scenes", None).await {
        state.current_scene = resp["currentProgramSceneName"].as_str().map(|s| s.to_string());
        if let Some(scenes_arr) = resp["scenes"].as_array() {
            state.scenes = scenes_arr
                .iter()
                .filter_map(|s| s["sceneName"].as_str().map(|n| n.to_string()))
                .collect();
        }
    }

    // 2. GetSceneItemList for current scene
    if let Some(ref scene) = state.current_scene {
        let req_data = serde_json::json!({ "sceneName": scene });
        if let Ok(resp) = send_obs_request(&mut ws, "GetSceneItemList", "req-sources", Some(req_data)).await {
            if let Some(items) = resp["sceneItems"].as_array() {
                state.sources = items
                    .iter()
                    .filter_map(|item| {
                        let id = item["sceneItemId"].as_i64()?;
                        let name = item["sourceName"].as_str()?.to_string();
                        let enabled = item["sceneItemEnabled"].as_bool().unwrap_or(true);
                        Some(ObsSourceItem { id, name, enabled })
                    })
                    .collect();
            }
        }
    }

    // 2. GetRecordStatus
    if let Ok(resp) = send_obs_request(&mut ws, "GetRecordStatus", "req-rec", None).await {
        state.is_recording = resp["outputActive"].as_bool().unwrap_or(false);
    }

    // 3. GetVirtualCamStatus
    if let Ok(resp) = send_obs_request(&mut ws, "GetVirtualCamStatus", "req-vcam", None).await {
        state.is_virtual_cam = resp["outputActive"].as_bool().unwrap_or(false);
    }

    state
}

pub async fn set_current_scene(scene_name: &str) -> Result<String, String> {
    let mut ws = connect_obs_ws().await?;
    let data = serde_json::json!({ "sceneName": scene_name });
    send_obs_request(&mut ws, "SetCurrentProgramScene", "set-scene", Some(data)).await?;
    info!(scene = %scene_name, "Switched OBS active scene");
    Ok(format!("Switched scene to '{}'", scene_name))
}

pub async fn toggle_record() -> Result<String, String> {
    let mut ws = connect_obs_ws().await?;
    let resp = send_obs_request(&mut ws, "ToggleRecord", "toggle-rec", None).await?;
    let active = resp["outputActive"].as_bool().unwrap_or(false);
    info!(recording = active, "Toggled OBS recording");
    Ok(if active {
        "OBS recording started".to_string()
    } else {
        "OBS recording stopped".to_string()
    })
}

pub async fn toggle_virtual_cam() -> Result<String, String> {
    let mut ws = connect_obs_ws().await?;
    let resp = send_obs_request(&mut ws, "ToggleVirtualCam", "toggle-vcam", None).await?;
    let active = resp["outputActive"].as_bool().unwrap_or(false);
    info!(virtual_cam = active, "Toggled OBS virtual camera");
    Ok(if active {
        "OBS virtual camera started".to_string()
    } else {
        "OBS virtual camera stopped".to_string()
    })
}

pub async fn toggle_source(scene: &str, item_id: i64, enabled: bool) -> Result<String, String> {
    let mut ws = connect_obs_ws().await?;
    let data = serde_json::json!({
        "sceneName": scene,
        "sceneItemId": item_id,
        "sceneItemEnabled": enabled
    });
    send_obs_request(&mut ws, "SetSceneItemEnabled", "toggle-source", Some(data)).await?;
    info!(scene = %scene, item_id = item_id, enabled = enabled, "Toggled OBS scene item");
    Ok(format!("Source {} in '{}' set to {}", item_id, scene, enabled))
}

/// Toggles OBS window focus in the Niri Wayland compositor
pub async fn toggle_obs_window() -> Result<String, String> {
    // Check if OBS is already focused
    let focused_output = Command::new("niri")
        .arg("msg")
        .arg("focused-window")
        .output()
        .map_err(|e| format!("Failed to call niri msg focused-window: {}", e))?;

    let focused_str = String::from_utf8_lossy(&focused_output.stdout);
    let is_obs_focused = focused_str.contains("com.obsproject.Studio") || focused_str.contains("Title: \"OBS ");

    if is_obs_focused {
        // Toggle to previous window
        let _ = Command::new("niri")
            .arg("msg")
            .arg("action")
            .arg("focus-window-previous")
            .spawn();
        return Ok("Toggled OBS to background".to_string());
    }

    // Otherwise, find OBS window ID from niri msg windows
    let windows_output = Command::new("niri")
        .arg("msg")
        .arg("windows")
        .output()
        .map_err(|e| format!("Failed to call niri msg windows: {}", e))?;

    let windows_str = String::from_utf8_lossy(&windows_output.stdout);
    let mut current_id: Option<String> = None;
    let mut target_id: Option<String> = None;

    for line in windows_str.lines() {
        if line.starts_with("Window ID ") {
            let id = line.trim_start_matches("Window ID ").split(':').next().unwrap_or("").trim();
            current_id = Some(id.to_string());
        } else if line.contains("com.obsproject.Studio") || line.contains("Title: \"OBS ") {
            if let Some(id) = current_id.clone() {
                target_id = Some(id);
                break;
            }
        }
    }

    if let Some(id) = target_id {
        let status = Command::new("niri")
            .arg("msg")
            .arg("action")
            .arg("focus-window")
            .arg("--id")
            .arg(&id)
            .status()
            .map_err(|e| format!("Failed to focus OBS window: {}", e))?;

        if status.success() {
            Ok(format!("Focused OBS window (ID: {})", id))
        } else {
            Err("Niri failed to focus OBS window".to_string())
        }
    } else {
        // If not found in windows, spawn it
        let _ = Command::new("obs").spawn();
        Ok("OBS window not open, launched OBS".to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_is_obs_running() {
        let running = is_obs_running();
        println!("is_obs_running: {}", running);
    }

    #[tokio::test]
    async fn test_query_obs_state_live() {
        let state = query_obs_state().await;
        if !is_obs_running() {
            assert!(!state.is_running);
        }
        println!("Queried OBS state: {:?}", state);
    }
}

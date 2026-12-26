use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::UnixStream;
use tracing::warn;

use crate::app_state::AppState;
use crate::pairing::{PairingSession, TrustedDevices};
use crate::protocol::WireMessage;

pub const CONTROL_SOCKET_READ_TIMEOUT: Duration = Duration::from_secs(5);

pub(super) async fn handle_control_client(
    stream: UnixStream,
    state_ref: Arc<AppState>,
    read_timeout: Duration,
) {
    let (reader, mut writer) = stream.into_split();
    let mut lines = BufReader::new(reader).lines();

    loop {
        let line = match tokio::time::timeout(read_timeout, lines.next_line()).await {
            Ok(Ok(Some(l))) => l,
            Ok(Ok(None)) => break,
            Ok(Err(e)) => {
                warn!(error = %e, "Control socket read error");
                break;
            }
            Err(_) => {
                warn!("Control socket client timed out waiting for request");
                let err = serde_json::json!({ "status": "error", "message": "Read timeout" });
                let mut resp_str = serde_json::to_string(&err).unwrap_or_default();
                resp_str.push('\n');
                let _ = writer.write_all(resp_str.as_bytes()).await;
                break;
            }
        };

        let parsed: serde_json::Value = match serde_json::from_str(&line) {
            Ok(v) => v,
            Err(e) => {
                warn!(error = %e, "Invalid JSON received on control socket");
                let err =
                    serde_json::json!({ "status": "error", "message": "Invalid JSON request" });
                let mut resp_str = serde_json::to_string(&err).unwrap_or_default();
                resp_str.push('\n');
                if writer.write_all(resp_str.as_bytes()).await.is_err() {
                    break;
                }
                continue;
            }
        };

        let action = parsed.get("action").and_then(|a| a.as_str()).unwrap_or("");
        let resp = dispatch_control_action(action, &parsed, &state_ref).await;
        let mut resp_str = serde_json::to_string(&resp).unwrap_or_default();
        resp_str.push('\n');
        if writer.write_all(resp_str.as_bytes()).await.is_err() {
            break;
        }
    }
}

async fn dispatch_control_action(
    action: &str,
    parsed: &serde_json::Value,
    state_ref: &Arc<AppState>,
) -> serde_json::Value {
    match action {
        "approve" => {
            let req_id = parsed.get("request_id").and_then(|r| r.as_str());
            let ok = match req_id {
                Some(id) => state_ref.resolve_pending_pairing(id, true).await,
                None => state_ref.resolve_first_pending_pairing(true).await.is_some(),
            };
            serde_json::json!({ "status": if ok { "ok" } else { "not_found" } })
        }
        "deny" => {
            let req_id = parsed.get("request_id").and_then(|r| r.as_str());
            let ok = match req_id {
                Some(id) => state_ref.resolve_pending_pairing(id, false).await,
                None => state_ref.resolve_first_pending_pairing(false).await.is_some(),
            };
            serde_json::json!({ "status": if ok { "ok" } else { "not_found" } })
        }
        "list_pending" => {
            let pending = state_ref.list_pending_pairings().await;
            serde_json::json!({ "status": "ok", "pending": pending })
        }
        "pair_start" => {
            let timeout_secs = parsed
                .get("timeout_secs")
                .and_then(|v| v.as_u64())
                .filter(|&v| v > 0 && v <= 3600)
                .unwrap_or(state_ref.config.security.pairing_timeout_secs);
            let resolved_endpoint = parsed
                .get("endpoint")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string())
                .unwrap_or_else(|| {
                    let host = if state_ref.config.server.bind_address == "0.0.0.0" {
                        crate::get_local_ip()
                            .map(|ip| ip.to_string())
                            .unwrap_or_else(|| "127.0.0.1".to_string())
                    } else {
                        state_ref.config.server.bind_address.clone()
                    };
                    format!("{}:{}", host, state_ref.config.server.port)
                });
            let session = PairingSession::new(
                resolved_endpoint.clone(),
                state_ref.identity.daemon_id,
                state_ref.config.device.resolved_name(),
                timeout_secs,
                state_ref.cert_fingerprint.clone(),
            );
            let qr_payload = serde_json::to_string(&session.payload).unwrap_or_default();
            let resp = serde_json::json!({
                "status": "ok",
                "endpoint": resolved_endpoint,
                "daemon_id": state_ref.identity.daemon_id,
                "device_name": state_ref.config.device.resolved_name(),
                "cert_fingerprint_sha256": state_ref.cert_fingerprint,
                "pairing_token": session.payload.pairing_token,
                "qr_payload": qr_payload,
                "expires_at": session.payload.expires_at,
                "timeout_secs": timeout_secs,
            });
            let mut pairing_lock = state_ref.active_pairing.lock().await;
            *pairing_lock = Some(session);
            resp
        }
        "pair_status" => {
            let mut pairing_lock = state_ref.active_pairing.lock().await;
            if pairing_lock.as_ref().is_some_and(|s| s.is_expired()) {
                *pairing_lock = None;
            }
            let active = pairing_lock.as_ref().map(|s| {
                serde_json::json!({
                    "endpoint": s.payload.endpoint,
                    "expires_at": s.payload.expires_at,
                })
            });
            drop(pairing_lock);
            let pending = state_ref.list_pending_pairings().await;
            let trusted_count = state_ref.trusted.lock().await.devices.len();
            serde_json::json!({
                "status": "ok",
                "active": active.is_some(),
                "active_pairing": active,
                "pending": pending,
                "paired_devices_count": trusted_count,
                "require_approval": state_ref.config.security.require_approval,
            })
        }
        "pair_cancel" => {
            let mut cleared = Vec::new();
            {
                let mut pairing_lock = state_ref.active_pairing.lock().await;
                if pairing_lock.take().is_some() {
                    cleared.push("active_pairing");
                }
            }
            let pending_ids: Vec<String> = {
                let lock = state_ref.pending_pairings.lock().await;
                lock.keys().cloned().collect()
            };
            for id in pending_ids {
                if state_ref.resolve_pending_pairing(&id, false).await {
                    cleared.push("pending_pairing");
                }
            }
            let runtime_dir = crate::runtime_state::resolve_secure_runtime_dir();
            let qr_path = runtime_dir.join("mconnect-qr.png");
            if crate::remove_regular_file_no_symlink(&qr_path).unwrap_or(false) {
                cleared.push("mconnect-qr.png");
            }
            serde_json::json!({ "status": "ok", "cleared": cleared })
        }
        "devices_list" => {
            let trusted_lock = state_ref.trusted.lock().await;
            serde_json::json!({
                "status": "ok",
                "devices": trusted_lock.devices,
                "paired_devices_count": trusted_lock.devices.len(),
            })
        }
        "devices_revoke" => {
            match parsed
                .get("device_id")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
            {
                None => serde_json::json!({ "status": "error", "message": "Missing device_id" }),
                Some(dev_id) => {
                    let (success, count, save_err) = {
                        let mut trusted_lock = state_ref.trusted.lock().await;
                        let removed = trusted_lock.revoke(dev_id);
                        let mut err = None;
                        if removed {
                            let trusted_path =
                                state_ref.config_dir.join(TrustedDevices::FILE_NAME);
                            if let Err(e) = trusted_lock.save(&trusted_path) {
                                err = Some(e.to_string());
                            } else if let Ok(meta) = std::fs::metadata(&trusted_path) {
                                if let Ok(mtime) = meta.modified() {
                                    let mut last_mtime = state_ref.last_trusted_mtime.lock().await;
                                    *last_mtime = Some(mtime);
                                }
                            }
                        }
                        (removed, trusted_lock.devices.len(), err)
                    };
                    if let Some(e) = save_err {
                        serde_json::json!({
                            "status": "error",
                            "message": format!("Failed to save trusted devices: {e}"),
                        })
                    } else {
                        if success {
                            state_ref.runtime.update_paired_count(count);
                            warn!(device_id = %dev_id, "Device revoked via control IPC; disconnecting active sessions");
                            let _ = state_ref.disconnect_tx().send(dev_id.to_string());
                        }
                        serde_json::json!({
                            "status": "ok",
                            "device_id": dev_id,
                            "success": success,
                            "paired_devices_count": count,
                        })
                    }
                }
            }
        }
        "devices_reload" => {
            let revoked = state_ref.reload_trusted_if_modified().await;
            let count = state_ref.trusted.lock().await.devices.len();
            serde_json::json!({
                "status": "ok",
                "revoked": revoked,
                "paired_devices_count": count,
            })
        }
        "get_state" => {
            let snap = state_ref.runtime.snapshot();
            serde_json::json!({ "status": "ok", "state": snap })
        }
        "get_fingerprint" => {
            serde_json::json!({ "status": "ok", "fingerprint": state_ref.cert_fingerprint })
        }
        "adb_connect" => match state_ref.runtime.get_connected_client_ip() {
            Some(ip) => match state_ref.wireless_adb.request_remote_enable(ip, &state_ref.runtime).await {
                Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                Err(err) => serde_json::json!({ "status": "error", "message": err }),
            },
            None => serde_json::json!({
                "status": "error",
                "message": "No Android device is currently connected to MConnect",
            }),
        },
        "adb_disconnect" => match state_ref.runtime.get_connected_client_ip() {
            Some(ip) => match state_ref.wireless_adb.request_remote_disable(ip, &state_ref.runtime).await {
                Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                Err(err) => serde_json::json!({ "status": "error", "message": err }),
            },
            None => {
                let st = state_ref.wireless_adb.get_state(None, &state_ref.runtime).await;
                if let Some(ep) = st.endpoint.as_deref() {
                    if let Ok(addr) = ep.parse::<SocketAddr>() {
                        let _ = state_ref.wireless_adb.disconnect_for_peer(addr.ip(), &state_ref.runtime).await;
                    }
                }
                serde_json::json!({ "status": "ok", "message": "Wireless ADB disconnected" })
            }
        },
        "adb_status" => {
            let peer_ip = state_ref.runtime.get_connected_client_ip();
            let st = state_ref.wireless_adb.get_state(peer_ip, &state_ref.runtime).await;
            serde_json::json!({ "status": "ok", "wireless_adb": st })
        }
        "adb_pair" => {
            let code = parsed
                .get("pairing_code")
                .and_then(|c| c.as_str())
                .unwrap_or("");
            match state_ref.runtime.get_connected_client_ip() {
                Some(ip) => match state_ref.wireless_adb.pair_for_peer(ip, code, &state_ref.runtime).await {
                    Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                    Err(err) => serde_json::json!({ "status": "error", "message": err }),
                },
                None => serde_json::json!({
                    "status": "error",
                    "message": "No Android device is currently connected to MConnect",
                }),
            }
        }
        "screen_start" => {
            let params = parsed.get("params").unwrap_or(&serde_json::Value::Null);
            match state_ref.runtime.get_connected_client_ip() {
                Some(ip) => {
                    match state_ref
                        .screen_share
                        .start_for_peer(ip, params, true, &state_ref.wireless_adb, &state_ref.runtime)
                        .await
                    {
                        Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                        Err(err) => serde_json::json!({ "status": "error", "message": err }),
                    }
                }
                None => serde_json::json!({
                    "status": "error",
                    "message": "No Android device is currently connected to MConnect",
                }),
            }
        }
        "screen_stop" => {
            let peer_ip = state_ref.runtime.get_connected_client_ip();
            match state_ref
                .screen_share
                .stop_and_disable_adb(peer_ip, &state_ref.wireless_adb, &state_ref.runtime)
                .await
            {
                Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                Err(err) => serde_json::json!({ "status": "error", "message": err }),
            }
        }
        "screen_off" => {
            let peer_ip = state_ref.runtime.get_connected_client_ip();
            match state_ref
                .screen_share
                .stop_and_power_off(peer_ip, &state_ref.wireless_adb, &state_ref.runtime)
                .await
            {
                Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                Err(err) => serde_json::json!({ "status": "error", "message": err }),
            }
        }
        "screen_status" => {
            let st = state_ref.screen_share.get_state().await;
            serde_json::json!({ "status": "ok", "screen_share": st })
        }
        "mic_toggle" => {
            if state_ref.runtime.get_connected_client_ip().is_none() {
                serde_json::json!({
                    "status": "error",
                    "message": "No Android device is currently connected",
                })
            } else {
                let enable = !state_ref.runtime.is_mic_active();
                let msg = WireMessage {
                    msg_type: "event".to_string(),
                    id: None,
                    payload: Some(serde_json::json!({
                        "event_type": "mic_set_enabled",
                        "data": { "enabled": enable },
                    })),
                };
                match state_ref.event_tx().send(msg) {
                    Ok(_) => serde_json::json!({
                        "status": "ok",
                        "enabled": enable,
                        "message": if enable { "Requested phone mic ON" } else { "Requested phone mic OFF" },
                    }),
                    Err(_) => serde_json::json!({
                        "status": "error",
                        "message": "No connected Android client",
                    }),
                }
            }
        }
        "camera_toggle" => {
            if state_ref.runtime.get_connected_client_ip().is_none() {
                serde_json::json!({
                    "status": "error",
                    "message": "No Android device is currently connected",
                })
            } else {
                let enable = !state_ref.runtime.is_camera_active();
                let msg = WireMessage {
                    msg_type: "event".to_string(),
                    id: None,
                    payload: Some(serde_json::json!({
                        "event_type": "camera_set_enabled",
                        "data": { "enabled": enable },
                    })),
                };
                match state_ref.event_tx().send(msg) {
                    Ok(_) => serde_json::json!({
                        "status": "ok",
                        "enabled": enable,
                        "message": if enable { "Requested virtual camera ON" } else { "Requested virtual camera OFF" },
                    }),
                    Err(_) => serde_json::json!({
                        "status": "error",
                        "message": "No connected Android client",
                    }),
                }
            }
        }
        "record_toggle" => match state_ref.discord.toggle_vc_record(&state_ref.runtime).await {
            Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
            Err(err) => serde_json::json!({ "status": "error", "message": err }),
        },
        "audio_bridge_toggle" => {
            if state_ref.runtime.get_connected_client_ip().is_none() {
                serde_json::json!({
                    "status": "error",
                    "message": "No Android device is currently connected",
                })
            } else {
                match state_ref.audio_bridge.toggle_from_desktop().await {
                    Ok(msg) => serde_json::json!({ "status": "ok", "message": msg }),
                    Err(err) => serde_json::json!({ "status": "error", "message": err }),
                }
            }
        }
        "audio_bridge_start" => {
            if state_ref.runtime.get_connected_client_ip().is_none() {
                serde_json::json!({
                    "status": "error",
                    "message": "No Android device is currently connected",
                })
            } else {
                let params = parsed.get("params").unwrap_or(parsed);
                match state_ref.audio_bridge.start_manual(params).await {
                    Ok(_) => serde_json::json!({ "status": "ok", "message": "Audio bridge started" }),
                    Err(err) => serde_json::json!({ "status": "error", "message": err }),
                }
            }
        }
        "audio_bridge_stop" => match state_ref.audio_bridge.stop_manual().await {
            Ok(_) => serde_json::json!({ "status": "ok", "message": "Audio bridge stopped" }),
            Err(err) => serde_json::json!({ "status": "error", "message": err }),
        },
        "audio_bridge_auto_toggle" => {
            let cur = state_ref.audio_bridge.get_state().await.auto_enabled;
            let next = parsed.get("enabled").and_then(|v| v.as_bool()).unwrap_or(!cur);
            match state_ref.audio_bridge.set_mode(&serde_json::json!({ "auto_enabled": next })).await {
                Ok(_) => serde_json::json!({
                    "status": "ok",
                    "enabled": next,
                    "message": if next { "Auto audio bridge enabled" } else { "Auto audio bridge disabled" },
                }),
                Err(err) => serde_json::json!({ "status": "error", "message": err }),
            }
        }
        _ => serde_json::json!({ "status": "unknown_action" }),
    }
}

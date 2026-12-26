use std::net::{IpAddr, SocketAddr};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use futures_util::SinkExt;
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::WebSocketStream;
use tracing::{info, warn};

use crate::app_state::AppState;
use crate::pairing::{PairedDevice, TrustedDevices};
use crate::protocol::{HelloPayload, PairRequestPayload, WireMessage, CURRENT_PROTOCOL_VERSION};

use super::MaybeTlsStream;

const CAPABILITIES: &[&str] = &[
    "audio_volume",
    "audio_mute",
    "app_launch",
    "system_metrics",
    "adb_wireless",
    "screen_share",
    "clipboard_images",
];

pub(super) async fn reject_auth_and_close(
    ws: &mut WebSocketStream<MaybeTlsStream>,
    state: &AppState,
    peer_ip: IpAddr,
    code: &str,
    message: &str,
    record_failure: bool,
) {
    if record_failure {
        let delay_ms = state.record_auth_failure(peer_ip).await;
        if delay_ms > 0 {
            tokio::time::sleep(Duration::from_millis(delay_ms.min(5000))).await;
        }
    }
    let err = WireMessage::auth_error(code, message);
    if let Ok(json) = serde_json::to_string(&err) {
        let _ = ws.send(Message::Text(json.into())).await;
    }
    let _ = ws.close(None).await;
}

/// Handles a `pair_request` message. Returns `Ok(Some(device_id))` when approved,
/// or `Ok(None)` when rejected and the caller should break out of the session loop.
pub(super) async fn handle_pair_request(
    ws: &mut WebSocketStream<MaybeTlsStream>,
    state: &AppState,
    peer_addr: SocketAddr,
    session_id: &str,
    peer_cert_fingerprint: Option<&str>,
    wire: WireMessage,
) -> Result<Option<String>, Box<dyn std::error::Error + Send + Sync>> {
    if state.check_auth_allowed(&peer_addr.ip()).await.is_err() {
        warn!(peer = %peer_addr, "Pair request rejected: IP locked out due to repeated failures");
        let err = WireMessage::auth_error(
            "TOO_MANY_REQUESTS",
            "Too many failed attempts. Temporary lockout in effect.",
        );
        ws.send(Message::Text(serde_json::to_string(&err)?.into()))
            .await?;
        let _ = ws.close(None).await;
        return Ok(None);
    }

    let payload: PairRequestPayload = match wire.payload {
        Some(p) => match serde_json::from_value(p) {
            Ok(parsed) => parsed,
            Err(e) => {
                warn!(peer = %peer_addr, error = %e, "Malformed pair_request payload");
                reject_auth_and_close(
                    ws,
                    state,
                    peer_addr.ip(),
                    "INVALID_PAYLOAD",
                    "Invalid pair request payload",
                    true,
                )
                .await;
                return Ok(None);
            }
        },
        None => {
            warn!(peer = %peer_addr, "Missing pair_request payload");
            reject_auth_and_close(
                ws,
                state,
                peer_addr.ip(),
                "INVALID_PAYLOAD",
                "Missing pair payload",
                true,
            )
            .await;
            return Ok(None);
        }
    };

    let is_token_valid = {
        let mut pairing_lock = state.active_pairing.lock().await;
        let mut valid = false;
        if let Some(session) = &*pairing_lock {
            valid = !session.is_expired()
                && crate::pairing::constant_time_eq(
                    &session.payload.pairing_token,
                    &payload.pairing_token,
                );
            if valid {
                *pairing_lock = None;
            }
        }
        valid
    };

    if !is_token_valid {
        warn!(peer = %peer_addr, "Pairing token rejected or expired");
        reject_auth_and_close(
            ws,
            state,
            peer_addr.ip(),
            "TOKEN_EXPIRED",
            "Pairing token is invalid or has expired",
            true,
        )
        .await;
        return Ok(None);
    }

    state.record_auth_success(&peer_addr.ip()).await;

    let is_approved = if state.config.security.require_approval {
        info!(
            device = %payload.device_name,
            device_id = %payload.device_id,
            peer = %peer_addr,
            "Pair request requires interactive desktop approval; awaiting confirmation"
        );
        let timeout_secs = state.config.security.pairing_timeout_secs;
        let (req_id, rx) = state
            .register_pending_pairing(
                payload.device_id.clone(),
                payload.device_name.clone(),
                peer_addr.ip(),
                timeout_secs,
            )
            .await;

        let (notif_decision_tx, notif_decision_rx) = tokio::sync::oneshot::channel::<bool>();
        let notif_close_tx = state.notifications.spawn_pairing_notification(
            req_id.clone(),
            payload.device_name.clone(),
            peer_addr.ip().to_string(),
            timeout_secs,
            notif_decision_tx,
        );

        let wait_notif = async {
            match notif_decision_rx.await {
                Ok(decision) => decision,
                Err(_) => std::future::pending().await,
            }
        };

        let approved = match tokio::time::timeout(Duration::from_secs(timeout_secs), async {
            tokio::select! {
                res = rx => res.unwrap_or(false),
                decision = wait_notif => {
                    state.resolve_pending_pairing(&req_id, decision).await;
                    decision
                }
            }
        })
        .await
        {
            Ok(approved) => approved,
            Err(_) => {
                warn!(request_id = %req_id, "Pair request timed out awaiting desktop approval");
                state.resolve_pending_pairing(&req_id, false).await;
                false
            }
        };

        let _ = notif_close_tx.send(());
        approved
    } else {
        true
    };

    if !is_approved {
        warn!(device = %payload.device_name, "Pairing was rejected or timed out by desktop operator");
        reject_auth_and_close(
            ws,
            state,
            peer_addr.ip(),
            "PAIRING_DENIED",
            "Pairing request was not approved by the desktop operator",
            false,
        )
        .await;
        return Ok(None);
    }

    let Some(peer_fp) = peer_cert_fingerprint.filter(|s| !s.trim().is_empty()) else {
        warn!(peer = %peer_addr, "Pair request rejected: missing mTLS client certificate");
        reject_auth_and_close(
            ws,
            state,
            peer_addr.ip(),
            "CLIENT_CERT_REQUIRED",
            "Mutual TLS client certificate is required for pairing",
            true,
        )
        .await;
        return Ok(None);
    };

    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs();

    let device = PairedDevice {
        device_id: payload.device_id.clone(),
        device_name: payload.device_name.clone(),
        client_cert_fingerprint_sha256: peer_fp.to_string(),
        paired_at_unix_secs: now,
    };

    let mut trusted_lock = state.trusted.lock().await;
    trusted_lock.add_or_update(device);
    let trusted_path = state.config_dir.join(TrustedDevices::FILE_NAME);
    let _ = trusted_lock.save(&trusted_path);
    let paired_count = trusted_lock.devices.len();
    if let Ok(meta) = std::fs::metadata(&trusted_path) {
        if let Ok(mtime) = meta.modified() {
            let mut last_mtime_lock = state.last_trusted_mtime.lock().await;
            *last_mtime_lock = Some(mtime);
        }
    }
    drop(trusted_lock);
    state.runtime.update_paired_count(paired_count);

    info!(
        device = %payload.device_name,
        device_id = %payload.device_id,
        client_cert_fp = %peer_fp,
        "mTLS pairing successful and approved (certificate fingerprint pinned)"
    );

    let reply = WireMessage::pair_response(wire.id, "approved", peer_fp);
    ws.send(Message::Text(serde_json::to_string(&reply)?.into()))
        .await?;

    state.runtime.set_client_connected(
        session_id.to_string(),
        payload.device_id.clone(),
        payload.device_name.clone(),
        peer_addr.ip().to_string(),
    );

    let welcome = WireMessage::welcome(
        state.identity.daemon_id,
        &state.config.device.resolved_name(),
        CAPABILITIES.to_vec(),
    );
    ws.send(Message::Text(serde_json::to_string(&welcome)?.into()))
        .await?;

    Ok(Some(payload.device_id))
}

/// Handles a `hello` authentication message. Returns `Ok(Some(device_id))` when
/// authenticated, or `Ok(None)` when rejected and the caller should close the socket.
pub(super) async fn handle_hello(
    ws: &mut WebSocketStream<MaybeTlsStream>,
    state: &AppState,
    peer_addr: SocketAddr,
    session_id: &str,
    peer_cert_fingerprint: Option<&str>,
    wire: WireMessage,
) -> Result<Option<String>, Box<dyn std::error::Error + Send + Sync>> {
    if state.check_auth_allowed(&peer_addr.ip()).await.is_err() {
        warn!(peer = %peer_addr, "Hello authentication rejected: IP locked out due to repeated failures");
        let err = WireMessage::auth_error(
            "TOO_MANY_REQUESTS",
            "Too many failed attempts. Temporary lockout in effect.",
        );
        ws.send(Message::Text(serde_json::to_string(&err)?.into()))
            .await?;
        let _ = ws.close(None).await;
        return Ok(None);
    }

    let payload: HelloPayload = match wire.payload {
        Some(p) => match serde_json::from_value(p) {
            Ok(parsed) => parsed,
            Err(e) => {
                warn!(peer = %peer_addr, error = %e, "Malformed hello payload");
                reject_auth_and_close(
                    ws,
                    state,
                    peer_addr.ip(),
                    "INVALID_PAYLOAD",
                    "Invalid hello payload",
                    true,
                )
                .await;
                return Ok(None);
            }
        },
        None => {
            warn!(peer = %peer_addr, "Missing hello payload");
            reject_auth_and_close(
                ws,
                state,
                peer_addr.ip(),
                "INVALID_PAYLOAD",
                "Missing hello payload",
                true,
            )
            .await;
            return Ok(None);
        }
    };

    if payload.protocol_version != CURRENT_PROTOCOL_VERSION {
        let err = WireMessage::auth_error("VERSION_MISMATCH", "Incompatible protocol version");
        ws.send(Message::Text(serde_json::to_string(&err)?.into()))
            .await?;
        return Ok(None);
    }

    let Some(peer_fp) = peer_cert_fingerprint.filter(|s| !s.trim().is_empty()) else {
        warn!(peer = %peer_addr, device_id = %payload.device_id, "Hello rejected: missing mTLS client certificate");
        reject_auth_and_close(
            ws,
            state,
            peer_addr.ip(),
            "CLIENT_CERT_REQUIRED",
            "Mutual TLS client certificate is required",
            true,
        )
        .await;
        return Ok(None);
    };

    let (is_trusted, device_known) = {
        let trusted_lock = state.trusted.lock().await;
        (
            trusted_lock.is_trusted(&payload.device_id, peer_fp),
            trusted_lock.contains_device(&payload.device_id),
        )
    };

    if !is_trusted {
        let (code, message) = if device_known {
            ("CERT_MISMATCH", "Client certificate fingerprint does not match paired device")
        } else {
            ("UNAUTHORIZED", "Device not paired or certificate revoked")
        };
        warn!(
            device_id = %payload.device_id,
            code,
            "Untrusted mTLS client authentication rejected"
        );
        reject_auth_and_close(ws, state, peer_addr.ip(), code, message, true).await;
        return Ok(None);
    }

    state.record_auth_success(&peer_addr.ip()).await;
    state.runtime.set_client_connected(
        session_id.to_string(),
        payload.device_id.clone(),
        payload.client_name.clone(),
        peer_addr.ip().to_string(),
    );

    info!(
        client = %payload.client_name,
        device_id = %payload.device_id,
        "Client authenticated successfully"
    );

    let welcome = WireMessage::welcome(
        state.identity.daemon_id,
        &state.config.device.resolved_name(),
        CAPABILITIES.to_vec(),
    );
    ws.send(Message::Text(serde_json::to_string(&welcome)?.into()))
        .await?;

    Ok(Some(payload.device_id))
}

use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use tokio::sync::{broadcast, OwnedSemaphorePermit};
use tokio_tungstenite::tungstenite::Message;
use tracing::{info, warn};
use uuid::Uuid;

use crate::app_state::AppState;
use crate::channels::StateWatchReceivers;
use crate::protocol::WireMessage;

use super::auth::{handle_hello, handle_pair_request, reject_auth_and_close};
use super::{is_handshake_timeout, MaybeTlsStream};

const WS_AUTH_TIMEOUT: Duration = Duration::from_secs(10);
const WS_IDLE_TIMEOUT: Duration = Duration::from_secs(50);
/// Upper bound for the WebSocket HTTP upgrade handshake. Prevents an idle unauthenticated TCP/TLS
/// connection from holding a socket/fd indefinitely.
pub(crate) const WS_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
const MIN_CONTROL_FRAME_BYTES: usize = 64 * 1024;
pub(super) const PRE_AUTH_MAX_TEXT_BYTES: usize = 64 * 1024;
const WS_CLIPBOARD_HEADROOM_BYTES: usize = 256 * 1024;
const HARD_MAX_WS_BYTES: usize = 4 * 1024 * 1024;

/// Computes `(max_frame_size, max_message_size)` for incoming WebSocket frames.
/// Uses the same value for both because OkHttp sends unfragmented single frames.
/// Default 1 MiB clipboard cap maps to exactly 1.25 MiB (`1_310_720` bytes).
pub(crate) fn ws_limits_for_clipboard(
    clipboard_enabled: bool,
    max_clipboard_bytes: usize,
) -> (usize, usize) {
    if !clipboard_enabled || max_clipboard_bytes == 0 {
        return (MIN_CONTROL_FRAME_BYTES, MIN_CONTROL_FRAME_BYTES);
    }
    let limit = max_clipboard_bytes
        .saturating_add(WS_CLIPBOARD_HEADROOM_BYTES)
        .clamp(MIN_CONTROL_FRAME_BYTES, HARD_MAX_WS_BYTES);
    (limit, limit)
}

pub(super) async fn handle_connection(
    stream: MaybeTlsStream,
    peer_addr: SocketAddr,
    state: Arc<AppState>,
    peer_cert_fingerprint: Option<String>,
    preauth_permit: Option<OwnedSemaphorePermit>,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let session_id = Uuid::new_v4().to_string();
    let mut authenticated_device_id: Option<String> = None;
    let res = run_ws_session_with_permit(
        stream,
        peer_addr,
        Arc::clone(&state),
        &session_id,
        &mut authenticated_device_id,
        peer_cert_fingerprint.as_deref(),
        preauth_permit,
    )
    .await;

    // Only tear down shared subsystems when the last active authenticated session disconnects.
    if authenticated_device_id.is_some() {
        state.audio_bridge.unregister_outbound_client(&session_id).await;
        state.clipboard.unregister_outbound_client(&session_id).await;
        let was_last_client = state.runtime.set_client_disconnected(&session_id);
        if was_last_client {
            state.audio_bridge.reconcile_client_disconnect().await;
            state.clipboard.reconcile_last_client_disconnect().await;
            state.discord.reconcile_client_disconnect(&state.runtime).await;
            state.camera.reconcile_client_disconnect(&state.runtime).await;
            state.notifications.reconcile_client_disconnect().await;
            state.wireless_adb.reconcile_client_disconnect(&state.runtime).await;
        }
    }

    info!(peer = %peer_addr, session_id = %session_id, device_id = ?authenticated_device_id, "Client disconnected");
    res
}

async fn flush_snapshots(
    ws: &mut tokio_tungstenite::WebSocketStream<MaybeTlsStream>,
    watch_rx: &mut StateWatchReceivers,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    for snap in watch_rx.snapshot_and_mark_seen() {
        ws.send(Message::Text(serde_json::to_string(&snap)?.into()))
            .await?;
    }
    Ok(())
}

/// Session entry point without a pre-auth admission permit. Used by session-level tests; the
/// server always goes through `handle_connection` / `run_ws_session_with_permit`.
#[cfg(test)]
pub(super) async fn run_ws_session(
    stream: MaybeTlsStream,
    peer_addr: SocketAddr,
    state: Arc<AppState>,
    session_id: &str,
    authenticated_device_id: &mut Option<String>,
    peer_cert_fingerprint: Option<&str>,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    run_ws_session_with_permit(
        stream,
        peer_addr,
        state,
        session_id,
        authenticated_device_id,
        peer_cert_fingerprint,
        None,
    )
    .await
}

/// Bounded WebSocket upgrade handshake. On timeout the accept future (and its underlying stream)
/// is dropped, closing the socket.
pub(crate) async fn accept_ws_with_timeout(
    stream: MaybeTlsStream,
    ws_config: tokio_tungstenite::tungstenite::protocol::WebSocketConfig,
    timeout: Duration,
) -> Result<
    tokio_tungstenite::WebSocketStream<MaybeTlsStream>,
    Box<dyn std::error::Error + Send + Sync>,
> {
    match tokio::time::timeout(
        timeout,
        tokio_tungstenite::accept_async_with_config(stream, Some(ws_config)),
    )
    .await
    {
        Ok(Ok(ws)) => Ok(ws),
        Ok(Err(e)) => Err(Box::new(e)),
        Err(_) => Err(Box::new(std::io::Error::new(
            std::io::ErrorKind::TimedOut,
            "WebSocket handshake timed out",
        ))),
    }
}

pub(super) async fn run_ws_session_with_permit(
    stream: MaybeTlsStream,
    peer_addr: SocketAddr,
    state: Arc<AppState>,
    session_id: &str,
    authenticated_device_id: &mut Option<String>,
    peer_cert_fingerprint: Option<&str>,
    mut preauth_permit: Option<OwnedSemaphorePermit>,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let (max_frame_size, max_message_size) = ws_limits_for_clipboard(
        state.config.clipboard.enabled,
        state.config.clipboard.max_size_bytes,
    );
    let mut ws_config = tokio_tungstenite::tungstenite::protocol::WebSocketConfig::default();
    ws_config.max_message_size = Some(max_message_size);
    ws_config.max_frame_size = Some(max_frame_size);
    let mut ws = match accept_ws_with_timeout(stream, ws_config, WS_HANDSHAKE_TIMEOUT).await {
        Ok(ws) => ws,
        Err(e) => {
            if is_handshake_timeout(e.as_ref()) {
                warn!(
                    peer = %peer_addr,
                    timeout_secs = WS_HANDSHAKE_TIMEOUT.as_secs(),
                    "WebSocket handshake timed out; closing connection"
                );
            } else {
                warn!(peer = %peer_addr, error = %e, "WebSocket handshake failed");
            }
            return Err(e);
        }
    };
    info!(
        peer = %peer_addr,
        max_frame_size,
        max_message_size,
        "WebSocket handshake completed"
    );

    // Subscribe to event_tx and state_watch only after authentication so idle unauthenticated
    // sockets never trigger host polling in metrics.rs or audio_router.rs.
    let mut event_rx: Option<broadcast::Receiver<WireMessage>> =
        authenticated_device_id.as_ref().map(|_| state.event_tx().subscribe());
    let mut watch_rx: Option<StateWatchReceivers> =
        authenticated_device_id.as_ref().map(|_| state.state_watch().subscribe());
    let mut audio_rx: Option<tokio::sync::mpsc::Receiver<Vec<u8>>> = if authenticated_device_id.is_some() {
        Some(state.audio_bridge.register_outbound_client(session_id).await)
    } else {
        None
    };
    let mut clipboard_rx: Option<tokio::sync::mpsc::Receiver<Vec<u8>>> =
        if authenticated_device_id.is_some() {
            Some(state.clipboard.register_outbound_client(session_id).await)
        } else {
            None
        };
    if let Some(wrx) = watch_rx.as_mut() {
        flush_snapshots(&mut ws, wrx).await?;
    }

    let mut disconnect_rx = state.disconnect_tx().subscribe();
    let initial_timeout = if authenticated_device_id.is_some() {
        WS_IDLE_TIMEOUT
    } else {
        WS_AUTH_TIMEOUT
    };
    let idle_sleep = tokio::time::sleep(initial_timeout);
    tokio::pin!(idle_sleep);

    loop {
        tokio::select! {
            biased;
            _ = &mut idle_sleep => {
                warn!(peer = %peer_addr, device_id = ?authenticated_device_id, "WebSocket idle timeout exceeded; closing stale connection");
                let _ = ws.close(None).await;
                break;
            }
            Ok(revoked_id) = disconnect_rx.recv() => {
                if authenticated_device_id.as_deref() == Some(&revoked_id) {
                    warn!(peer = %peer_addr, device_id = %revoked_id, "Device authorization revoked; terminating connection immediately");
                    let err = WireMessage::auth_error("REVOKED", "Device authorization has been revoked");
                    let _ = ws.send(Message::Text(serde_json::to_string(&err)?.into())).await;
                    let _ = ws.close(None).await;
                    break;
                }
            }
            bin_opt = async {
                match audio_rx.as_mut() {
                    Some(rx) => rx.recv().await,
                    None => std::future::pending().await,
                }
            } => {
                match bin_opt {
                    Some(frame) => {
                        ws.send(Message::Binary(frame.into())).await?;
                    }
                    None => {
                        audio_rx = None;
                    }
                }
            }
            watch_msg = async {
                match watch_rx.as_mut() {
                    Some(rx) => rx.next_event().await,
                    None => std::future::pending().await,
                }
            } => {
                match watch_msg {
                    Some(msg) => {
                        ws.send(Message::Text(serde_json::to_string(&msg)?.into())).await?;
                    }
                    None => {
                        watch_rx = None;
                    }
                }
            }
            event_res = async {
                match event_rx.as_mut() {
                    Some(rx) => rx.recv().await,
                    None => std::future::pending().await,
                }
            } => {
                match event_res {
                    Ok(event_msg) => {
                        ws.send(Message::Text(serde_json::to_string(&event_msg)?.into())).await?;
                    }
                    Err(broadcast::error::RecvError::Lagged(skipped)) => {
                        warn!(peer = %peer_addr, skipped, "Discrete event receiver lagged; resyncing state snapshots");
                        if let Some(wrx) = watch_rx.as_mut() {
                            flush_snapshots(&mut ws, wrx).await?;
                        }
                    }
                    Err(broadcast::error::RecvError::Closed) => {
                        event_rx = None;
                    }
                }
            }
            msg_opt = ws.next() => {
                if authenticated_device_id.is_some() {
                    idle_sleep.as_mut().reset(tokio::time::Instant::now() + WS_IDLE_TIMEOUT);
                }
                let msg = match msg_opt {
                    Some(Ok(m)) => m,
                    Some(Err(e)) => return Err(Box::new(e)),
                    None => break,
                };

                match msg {
                    Message::Text(text) => {
                        if authenticated_device_id.is_none() && text.len() > PRE_AUTH_MAX_TEXT_BYTES {
                            warn!(
                                peer = %peer_addr,
                                bytes = text.len(),
                                limit = PRE_AUTH_MAX_TEXT_BYTES,
                                "Rejected oversized pre-authentication text message"
                            );
                            let err = WireMessage::auth_error(
                                "PAYLOAD_TOO_LARGE",
                                "Message exceeds pre-authentication size limit",
                            );
                            let _ = ws.send(Message::Text(serde_json::to_string(&err)?.into())).await;
                            break;
                        }

                        let wire: WireMessage = match serde_json::from_str(&text) {
                            Ok(w) => w,
                            Err(e) => {
                                warn!(peer = %peer_addr, error = %e, "Invalid JSON message received");
                                if authenticated_device_id.is_none() {
                                    reject_auth_and_close(
                                        &mut ws,
                                        &state,
                                        peer_addr.ip(),
                                        "INVALID_PAYLOAD",
                                        "Malformed JSON message",
                                        true,
                                    )
                                    .await;
                                    break;
                                }
                                continue;
                            }
                        };

                        match wire.msg_type.as_str() {
                            "ping" => {
                                if authenticated_device_id.is_none() {
                                    warn!(peer = %peer_addr, "Rejected unauthenticated JSON ping");
                                    reject_auth_and_close(
                                        &mut ws,
                                        &state,
                                        peer_addr.ip(),
                                        "UNAUTHORIZED",
                                        "Must authenticate with hello first",
                                        false,
                                    )
                                    .await;
                                    break;
                                }
                                let pong = WireMessage::pong(wire.id);
                                ws.send(Message::Text(serde_json::to_string(&pong)?.into())).await?;
                            }
                            "pair_request" => {
                                match handle_pair_request(&mut ws, &state, peer_addr, session_id, peer_cert_fingerprint, wire).await? {
                                    Some(dev_id) => {
                                        *authenticated_device_id = Some(dev_id);
                                        // Authentication completed: release the pre-auth admission permit so
                                        // only unauthenticated handshakes count against the cap.
                                        drop(preauth_permit.take());
                                        event_rx = Some(state.event_tx().subscribe());
                                        audio_rx = Some(state.audio_bridge.register_outbound_client(session_id).await);
                                        clipboard_rx = Some(state.clipboard.register_outbound_client(session_id).await);
                                        let mut new_watch_rx = state.state_watch().subscribe();
                                        flush_snapshots(&mut ws, &mut new_watch_rx).await?;
                                        watch_rx = Some(new_watch_rx);
                                        idle_sleep.as_mut().reset(tokio::time::Instant::now() + WS_IDLE_TIMEOUT);
                                    }
                                    None => break,
                                }
                            }
                            "hello" => {
                                match handle_hello(&mut ws, &state, peer_addr, session_id, peer_cert_fingerprint, wire).await? {
                                    Some(dev_id) => {
                                        *authenticated_device_id = Some(dev_id);
                                        // Authentication completed: release the pre-auth admission permit so
                                        // only unauthenticated handshakes count against the cap.
                                        drop(preauth_permit.take());
                                        event_rx = Some(state.event_tx().subscribe());
                                        audio_rx = Some(state.audio_bridge.register_outbound_client(session_id).await);
                                        clipboard_rx = Some(state.clipboard.register_outbound_client(session_id).await);
                                        let mut new_watch_rx = state.state_watch().subscribe();
                                        flush_snapshots(&mut ws, &mut new_watch_rx).await?;
                                        watch_rx = Some(new_watch_rx);
                                        idle_sleep.as_mut().reset(tokio::time::Instant::now() + WS_IDLE_TIMEOUT);
                                    }
                                    None => break,
                                }
                            }
                            "command" => {
                                if authenticated_device_id.is_none() {
                                    let err = WireMessage::auth_error("UNAUTHORIZED", "Must authenticate with hello first");
                                    ws.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                                    break;
                                }
                                handle_command(&mut ws, &state, session_id, peer_addr, wire).await?;
                            }
                            other => {
                                warn!(msg_type = other, "Unhandled wire message type");
                            }
                        }
                    }
                    Message::Binary(bytes) => {
                        if authenticated_device_id.is_some() {
                            match bytes.first().copied() {
                                Some(crate::actions::clipboard_image::FRAME_CLIPBOARD_IMAGE) => {
                                    if !state.config.clipboard.enabled || !state.config.clipboard.sync_images {
                                        continue;
                                    }
                                    if bytes.len() <= crate::actions::clipboard_image::MAX_IMAGE_BINARY_FRAME_BYTES {
                                        if let Some(reply) = state
                                            .clipboard
                                            .handle_image_chunk(session_id, &bytes, &state.runtime)
                                            .await
                                        {
                                            ws.send(Message::Text(serde_json::to_string(&reply)?.into()))
                                                .await?;
                                        }
                                    } else {
                                        warn!(peer = %peer_addr, bytes = bytes.len(), "Oversized clipboard image chunk rejected");
                                    }
                                }
                                Some(prefix) if bytes.len() <= 4096 => {
                                    if prefix == crate::actions::audio_bridge::FRAME_PHONE_TO_PC
                                        || prefix == crate::actions::audio_bridge::FRAME_PC_TO_PHONE
                                    {
                                        state.audio_bridge.handle_incoming_frame(&bytes).await;
                                    } else {
                                        state.discord.write_phone_mic_chunk(&bytes).await;
                                    }
                                }
                                Some(_) => {
                                    warn!(peer = %peer_addr, bytes = bytes.len(), "Oversized binary audio chunk rejected (> 4KB)");
                                }
                                None => {}
                            }
                        }
                    }
                    Message::Ping(data) => {
                        if authenticated_device_id.is_some() {
                            ws.send(Message::Pong(data)).await?;
                        }
                    }
                    Message::Close(_) => {
                        info!(peer = %peer_addr, "Client initiated clean disconnect");
                        break;
                    }
                    _ => {}
                }
            }
            clip_opt = async {
                match clipboard_rx.as_mut() {
                    Some(rx) => rx.recv().await,
                    None => std::future::pending().await,
                }
            } => {
                match clip_opt {
                    Some(frame) => {
                        ws.send(Message::Binary(frame.into())).await?;
                    }
                    None => {
                        clipboard_rx = None;
                    }
                }
            }
        }
    }

    Ok(())
}

async fn handle_command(
    ws: &mut tokio_tungstenite::WebSocketStream<MaybeTlsStream>,
    state: &Arc<AppState>,
    session_id: &str,
    peer_addr: SocketAddr,
    wire: WireMessage,
) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let action = wire
        .payload
        .as_ref()
        .and_then(|p| p.get("action").and_then(|a| a.as_str()))
        .unwrap_or("unknown");

    let default_params = serde_json::Value::Null;
    let params = wire
        .payload
        .as_ref()
        .and_then(|p| p.get("params"))
        .unwrap_or_else(|| wire.payload.as_ref().unwrap_or(&default_params));

    let mut post_send_stream: Option<(uuid::Uuid, Arc<Vec<u8>>)> = None;
    let (success, message, data) = if action == "clipboard_set" {
        if !state.config.clipboard.enabled {
            (
                false,
                "Clipboard sync is disabled on desktop".to_string(),
                None,
            )
        } else {
            match state
                .clipboard
                .set_clipboard_with_limit(
                    params,
                    state.config.clipboard.max_size_bytes,
                    &state.runtime,
                )
                .await
            {
                Ok(msg) => (true, msg, None),
                Err(err) => (false, err, None),
            }
        }
    } else if action == "clipboard_image_offer" {
        if !state.config.clipboard.enabled || !state.config.clipboard.sync_images {
            (
                false,
                "Clipboard image sync is disabled on desktop".to_string(),
                None,
            )
        } else {
            match state
                .clipboard
                .handle_image_offer(
                    session_id,
                    params,
                    state.config.clipboard.max_image_size_bytes,
                )
                .await
            {
                Ok(msg) => (true, msg, None),
                Err(err) => (false, err, None),
            }
        }
    } else if action == "clipboard_image_abort" {
        let msg = state.clipboard.handle_image_abort(session_id, params).await;
        (true, msg, None)
    } else if action == "clipboard_image_ack" {
        (true, "Acknowledged".to_string(), None)
    } else if action == "clipboard_get" {
        if !state.config.clipboard.enabled {
            (
                false,
                "Clipboard sync is disabled on desktop".to_string(),
                None,
            )
        } else {
            match state
                .clipboard
                .get_clipboard_data_for_session(session_id, &state.config.clipboard)
                .await
            {
                Ok((val, stream_opt)) => {
                    post_send_stream = stream_opt;
                    (true, "Clipboard retrieved".to_string(), Some(val))
                }
                Err(err) => (false, err, None),
            }
        }
    } else {
        match crate::actions::execute_action_for_peer(state, action, params, Some(peer_addr.ip()))
            .await
        {
            Ok(msg) => (true, msg, None),
            Err(err) => (false, err, None),
        }
    };

    let result = WireMessage::command_result_with_data(wire.id, action, success, &message, data);
    ws.send(Message::Text(serde_json::to_string(&result)?.into()))
        .await?;
    if let Some((transfer_id, bytes)) = post_send_stream {
        state
            .clipboard
            .start_session_image_stream(session_id, transfer_id, bytes)
            .await;
    }
    Ok(())
}

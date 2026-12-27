use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, UnixStream};
use tokio::sync::Semaphore;
use tokio_tungstenite::tungstenite::Message;
use uuid::Uuid;

use crate::actions::obs::ObsState;
use crate::app_state::AppState;
use crate::channels::DaemonChannels;
use crate::config::Config;
use crate::identity::DeviceIdentity;
use crate::pairing::{PairedDevice, PairingSession, TrustedDevices};
use crate::protocol::{WireMessage, CURRENT_PROTOCOL_VERSION};
use crate::runtime_state::RuntimeState;

use super::control::handle_control_client;
use super::session::{
    accept_ws_with_timeout, run_ws_session, run_ws_session_with_permit, ws_limits_for_clipboard,
    PRE_AUTH_MAX_TEXT_BYTES, WS_HANDSHAKE_TIMEOUT,
};
use super::{
    accept_backoff_delay, accept_tls_with_timeout, classify_accept_error, is_handshake_timeout,
    is_trusted_peer_ip, try_acquire_preauth_permit, AcceptErrorAction, DeckServer, MaybeTlsStream,
    ServerError, MAX_PREAUTH_CONNECTIONS, TLS_HANDSHAKE_TIMEOUT,
};

fn make_test_state(config: Config, config_dir: PathBuf, trusted: TrustedDevices) -> Arc<AppState> {
    Arc::new(AppState::new(
        Arc::new(DeviceIdentity::new()),
        Arc::new(config),
        config_dir,
        RuntimeState::new(),
        DaemonChannels::new(),
        trusted,
        None,
        None,
        None,
    ))
}

#[tokio::test]
async fn test_reload_trusted_devices_detects_revocation() {
    let temp_dir = std::env::temp_dir().join(format!("mconnect-server-test-{}", Uuid::new_v4()));
    let _ = std::fs::create_dir_all(&temp_dir);

    let trusted_path = temp_dir.join(TrustedDevices::FILE_NAME);
    let mut trusted = TrustedDevices::default();
    trusted.add_or_update(PairedDevice {
        device_id: "dev-1".to_string(),
        device_name: "Phone 1".to_string(),
        client_cert_fingerprint_sha256: "AA:11".to_string(),
        paired_at_unix_secs: 1000,
    });
    trusted.add_or_update(PairedDevice {
        device_id: "dev-2".to_string(),
        device_name: "Phone 2".to_string(),
        client_cert_fingerprint_sha256: "BB:22".to_string(),
        paired_at_unix_secs: 2000,
    });
    trusted.save(&trusted_path).unwrap();

    let mtime = std::fs::metadata(&trusted_path).unwrap().modified().unwrap();
    let state = make_test_state(Config::default(), temp_dir.clone(), trusted.clone());
    *state.last_trusted_mtime.lock().await = Some(mtime);
    let mut disconnect_rx = state.disconnect_tx().subscribe();

    assert!(state.reload_trusted_if_modified().await.is_empty());

    tokio::time::sleep(Duration::from_millis(50)).await;
    trusted.revoke("dev-1");
    trusted.save(&trusted_path).unwrap();

    let revoked = state.reload_trusted_if_modified().await;
    assert_eq!(revoked, vec!["dev-1".to_string()]);
    assert_eq!(disconnect_rx.try_recv().unwrap(), "dev-1");

    let lock = state.trusted.lock().await;
    assert!(!lock.is_trusted("dev-1", "AA:11"));
    assert!(lock.is_trusted("dev-2", "BB:22"));

    let _ = std::fs::remove_dir_all(&temp_dir);
}

#[test]
fn test_is_trusted_peer_ip() {
    use std::str::FromStr;

    assert!(is_trusted_peer_ip(&IpAddr::from_str("127.0.0.1").unwrap()));
    assert!(is_trusted_peer_ip(&IpAddr::from_str("::1").unwrap()));
    assert!(is_trusted_peer_ip(&IpAddr::from_str("10.0.0.1").unwrap()));
    assert!(is_trusted_peer_ip(
        &IpAddr::from_str("172.16.5.10").unwrap()
    ));
    assert!(is_trusted_peer_ip(
        &IpAddr::from_str("192.168.1.100").unwrap()
    ));
    assert!(is_trusted_peer_ip(
        &IpAddr::from_str("169.254.1.1").unwrap()
    ));
    assert!(!is_trusted_peer_ip(&IpAddr::from_str("8.8.8.8").unwrap()));
    assert!(!is_trusted_peer_ip(&IpAddr::from_str("1.1.1.1").unwrap()));
    assert!(!is_trusted_peer_ip(
        &IpAddr::from_str("142.250.190.46").unwrap()
    ));
}

#[tokio::test]
async fn test_auth_rate_limiting_lockout() {
    use std::str::FromStr;

    let ip = IpAddr::from_str("192.168.1.55").unwrap();
    let state = make_test_state(
        Config::default(),
        PathBuf::from("/tmp"),
        TrustedDevices::default(),
    );

    assert!(state.check_auth_allowed(&ip).await.is_ok());
    for _ in 0..4 {
        assert_eq!(state.record_auth_failure(ip).await, 0);
    }
    assert!(state.check_auth_allowed(&ip).await.is_ok());
    assert_eq!(state.record_auth_failure(ip).await, 1000);
    for _ in 5..9 {
        state.record_auth_failure(ip).await;
    }
    assert_eq!(state.record_auth_failure(ip).await, 60_000);
    assert!(state.check_auth_allowed(&ip).await.is_err());

    state.record_auth_success(&ip).await;
    assert!(state.check_auth_allowed(&ip).await.is_ok());
}

#[tokio::test]
async fn test_pending_pairing_approval_and_denial_flow() {
    use std::str::FromStr;

    let ip = IpAddr::from_str("192.168.1.100").unwrap();
    let state = make_test_state(
        Config::default(),
        PathBuf::from("/tmp"),
        TrustedDevices::default(),
    );

    let (req_id, rx) = state
        .register_pending_pairing("dev-pixel-9".to_string(), "Pixel 9 Pro".to_string(), ip, 60)
        .await;
    let list = state.list_pending_pairings().await;
    assert_eq!(list.len(), 1);
    assert_eq!(list[0]["request_id"], req_id);
    assert!(state.resolve_pending_pairing(&req_id, true).await);
    assert!(rx.await.unwrap());
    assert!(state.list_pending_pairings().await.is_empty());

    let (req_id2, rx2) = state
        .register_pending_pairing("dev-pixel-9".to_string(), "Pixel 9 Pro".to_string(), ip, 60)
        .await;
    assert!(state.resolve_pending_pairing(&req_id2, false).await);
    assert!(!rx2.await.unwrap());
}

#[tokio::test]
async fn test_multi_pending_pairing_resolution_preserves_remaining() {
    use std::str::FromStr;

    let ip = IpAddr::from_str("192.168.1.100").unwrap();
    let state = make_test_state(
        Config::default(),
        PathBuf::from("/tmp"),
        TrustedDevices::default(),
    );

    let (req_id1, _rx1) = state
        .register_pending_pairing("dev-1".to_string(), "Phone 1".to_string(), ip, 60)
        .await;
    let (req_id2, _rx2) = state
        .register_pending_pairing("dev-2".to_string(), "Phone 2".to_string(), ip, 60)
        .await;
    assert_eq!(state.list_pending_pairings().await.len(), 2);

    assert!(state.resolve_pending_pairing(&req_id1, true).await);
    let remaining = state.list_pending_pairings().await;
    assert_eq!(remaining.len(), 1);
    assert_eq!(remaining[0]["device_id"], "dev-2");

    assert_eq!(
        state.resolve_first_pending_pairing(true).await,
        Some(req_id2)
    );
    assert_eq!(state.list_pending_pairings().await.len(), 0);
}

#[test]
fn test_ws_limits_for_clipboard() {
    assert_eq!(
        ws_limits_for_clipboard(true, 1_048_576),
        (1_310_720, 1_310_720)
    );
    assert_eq!(ws_limits_for_clipboard(false, 1_048_576), (65_536, 65_536));
    assert_eq!(ws_limits_for_clipboard(true, 0), (65_536, 65_536));
    assert_eq!(
        ws_limits_for_clipboard(true, 100 * 1024 * 1024),
        (4 * 1024 * 1024, 4 * 1024 * 1024)
    );
}

#[tokio::test]
async fn test_ws_large_clipboard_error_keeps_session_and_preauth_is_capped() {
    let mut config = Config::default();
    config.clipboard.max_size_bytes = 32 * 1024;
    let state = make_test_state(config, PathBuf::from("/tmp"), TrustedDevices::default());

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let server_state = Arc::clone(&state);
    let server_task = tokio::spawn(async move {
        let (stream, peer) = listener.accept().await.unwrap();
        let mut auth_id = Some("test-device".to_string());
        let _ = run_ws_session(
            MaybeTlsStream::Plain(stream),
            peer,
            server_state,
            "test-session",
            &mut auth_id,
            None,
        )
        .await;
    });

    let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}"))
        .await
        .unwrap();
    let cmd = serde_json::json!({
        "type": "command",
        "id": "clip-big-1",
        "payload": {
            "action": "clipboard_set",
            "params": {
                "text": "x".repeat(32 * 1024 + 1),
                "timestamp": 1715421234567u64,
            }
        }
    });
    client
        .send(Message::Text(cmd.to_string().into()))
        .await
        .unwrap();

    let resp_msg = client
        .next()
        .await
        .expect("expected result")
        .expect("ws must stay open");
    let resp_json: serde_json::Value =
        serde_json::from_str(resp_msg.to_text().unwrap()).unwrap();
    assert_eq!(resp_json["type"], "result");
    assert_eq!(resp_json["id"], "clip-big-1");
    assert_eq!(resp_json["payload"]["success"], false);
    assert!(resp_json["payload"]["message"]
        .as_str()
        .unwrap_or("")
        .contains("exceeds maximum size"));

    let ping = serde_json::json!({ "type": "ping", "id": "p-1" });
    client
        .send(Message::Text(ping.to_string().into()))
        .await
        .unwrap();
    let pong_msg = client
        .next()
        .await
        .expect("expected pong")
        .expect("ws must stay open");
    let pong_json: serde_json::Value =
        serde_json::from_str(pong_msg.to_text().unwrap()).unwrap();
    assert_eq!(pong_json["type"], "pong");
    assert_eq!(pong_json["id"], "p-1");

    let _ = client.close(None).await;
    server_task.await.unwrap();

    let listener2 = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr2 = listener2.local_addr().unwrap();
    let server_state2 = Arc::clone(&state);
    let server_task2 = tokio::spawn(async move {
        let (stream, peer) = listener2.accept().await.unwrap();
        let mut auth_id = None;
        let _ = run_ws_session(
            MaybeTlsStream::Plain(stream),
            peer,
            server_state2,
            "test-session-2",
            &mut auth_id,
            None,
        )
        .await;
    });

    let (mut unauth_client, _) = tokio_tungstenite::connect_async(format!("ws://{addr2}"))
        .await
        .unwrap();
    unauth_client
        .send(Message::Text(
            "a".repeat(PRE_AUTH_MAX_TEXT_BYTES + 1024).into(),
        ))
        .await
        .unwrap();

    let err_msg = unauth_client
        .next()
        .await
        .expect("expected auth_error")
        .expect("valid ws message");
    let err_json: serde_json::Value =
        serde_json::from_str(err_msg.to_text().unwrap()).unwrap();
    assert_eq!(err_json["type"], "auth_error");
    assert_eq!(err_json["payload"]["code"], "PAYLOAD_TOO_LARGE");

    server_task2.await.unwrap();
}

#[tokio::test]
async fn test_bind_fails_closed_when_tls_identity_is_invalid() {
    let temp_dir = std::env::temp_dir().join(format!("mconnect-tls-fail-test-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&temp_dir).unwrap();
    std::fs::create_dir(temp_dir.join(crate::tls::CERT_FILE_NAME)).unwrap();
    std::fs::create_dir(temp_dir.join(crate::tls::KEY_FILE_NAME)).unwrap();

    let mut config = Config::default();
    config.server.tls_enabled = true;
    config.server.bind_address = "127.0.0.1".to_string();
    config.server.port = 0;

    let res = DeckServer::bind(
        Arc::new(config),
        Arc::new(DeviceIdentity::new()),
        temp_dir.clone(),
        RuntimeState::new(),
    )
    .await;

    let _ = std::fs::remove_dir_all(&temp_dir);
    assert!(
        matches!(res, Err(ServerError::Tls(_))),
        "expected ServerError::Tls when TLS identity cannot be loaded"
    );
}

#[tokio::test]
async fn test_malformed_unauth_json_and_payloads_return_auth_error_close_and_rate_limit() {
    let state = make_test_state(
        Config::default(),
        PathBuf::from("/tmp"),
        TrustedDevices::default(),
    );

    let bad_messages = vec![
        "{not-json".to_string(),
        serde_json::json!({ "type": "pair_request", "id": "pr-1" }).to_string(),
        serde_json::json!({ "type": "pair_request", "id": "pr-2", "payload": { "bad": 1 } })
            .to_string(),
        serde_json::json!({ "type": "hello", "id": "h-1" }).to_string(),
        serde_json::json!({ "type": "hello", "id": "h-2", "payload": { "protocol_version": "wrong" } }).to_string(),
    ];

    for (idx, raw) in bad_messages.into_iter().enumerate() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_state = Arc::clone(&state);
        let server_task = tokio::spawn(async move {
            let (stream, peer) = listener.accept().await.unwrap();
            let mut auth_id = None;
            let _ = run_ws_session(
                MaybeTlsStream::Plain(stream),
                peer,
                server_state,
                "test-session",
                &mut auth_id,
                None,
            )
            .await;
        });

        let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}"))
            .await
            .unwrap();
        client.send(Message::Text(raw.into())).await.unwrap();

        let err_msg = client
            .next()
            .await
            .unwrap_or_else(|| panic!("case {idx}: expected auth_error"))
            .unwrap_or_else(|e| panic!("case {idx}: expected valid ws msg, got {e}"));
        let err_json: serde_json::Value =
            serde_json::from_str(err_msg.to_text().unwrap()).unwrap();
        assert_eq!(err_json["type"], "auth_error", "case {idx}: {err_json}");
        assert_eq!(
            err_json["payload"]["code"], "INVALID_PAYLOAD",
            "case {idx}: {err_json}"
        );

        match client.next().await {
            None | Some(Ok(Message::Close(_))) => {}
            other => panic!("case {idx}: expected socket close, got {other:?}"),
        }

        server_task.await.unwrap();
    }

    let loopback: IpAddr = "127.0.0.1".parse().unwrap();
    let failures = state.auth_failures.lock().await;
    assert_eq!(failures.get(&loopback).map(|(c, _)| *c), Some(5));
}

#[tokio::test]
async fn test_denied_pairing_sends_auth_error_and_closes_socket() {
    let temp_dir = std::env::temp_dir().join(format!("mconnect-deny-test-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&temp_dir).unwrap();

    let mut config = Config::default();
    config.security.require_approval = true;
    config.security.pairing_timeout_secs = 2;

    let state = make_test_state(config, temp_dir.clone(), TrustedDevices::default());
    let session = PairingSession::new(
        "127.0.0.1:0".to_string(),
        Uuid::new_v4(),
        "daemon-test".to_string(),
        60,
        None,
    );
    let token = session.payload.pairing_token.clone();
    *state.active_pairing.lock().await = Some(session);

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let server_state = Arc::clone(&state);
    let server_task = tokio::spawn(async move {
        let (stream, peer) = listener.accept().await.unwrap();
        let mut auth_id = None;
        let _ = run_ws_session(
            MaybeTlsStream::Plain(stream),
            peer,
            server_state,
            "test-session",
            &mut auth_id,
            None,
        )
        .await;
    });

    let deny_state = Arc::clone(&state);
    let deny_task = tokio::spawn(async move {
        for _ in 0..50 {
            if deny_state
                .resolve_first_pending_pairing(false)
                .await
                .is_some()
            {
                return true;
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        false
    });

    let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}"))
        .await
        .unwrap();
    let req = serde_json::json!({
        "type": "pair_request",
        "id": "pr-deny-1",
        "payload": {
            "pairing_token": token,
            "device_id": "dev-deny",
            "device_name": "Test Phone"
        }
    });
    client
        .send(Message::Text(req.to_string().into()))
        .await
        .unwrap();

    let reply = client
        .next()
        .await
        .expect("expected auth_error")
        .expect("valid ws frame");
    let reply_json: serde_json::Value = serde_json::from_str(reply.to_text().unwrap()).unwrap();
    assert_eq!(reply_json["type"], "auth_error");
    assert_eq!(reply_json["payload"]["code"], "PAIRING_DENIED");

    match client.next().await {
        None | Some(Ok(Message::Close(_))) => {}
        other => panic!("expected socket close after PAIRING_DENIED, got {other:?}"),
    }

    assert!(deny_task.await.unwrap());
    server_task.await.unwrap();
    let _ = std::fs::remove_dir_all(&temp_dir);
}

#[tokio::test]
async fn test_event_rx_subscribed_only_after_auth() {
    let mut trusted = TrustedDevices::default();
    trusted.add_or_update(PairedDevice {
        device_id: "dev-auth".to_string(),
        device_name: "Auth Phone".to_string(),
        client_cert_fingerprint_sha256: "AA:BB:CC:DD".to_string(),
        paired_at_unix_secs: 1000,
    });

    let temp_dir =
        std::env::temp_dir().join(format!("mconnect-event-gate-test-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&temp_dir).unwrap();
    let state = make_test_state(Config::default(), temp_dir.clone(), trusted);

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let server_state = Arc::clone(&state);
    let server_task = tokio::spawn(async move {
        let (stream, peer) = listener.accept().await.unwrap();
        let mut auth_id = None;
        let _ = run_ws_session(
            MaybeTlsStream::Plain(stream),
            peer,
            server_state,
            "test-session",
            &mut auth_id,
            Some("AA:BB:CC:DD"),
        )
        .await;
    });

    let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}"))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(50)).await;
    assert_eq!(state.event_tx().receiver_count(), 0);
    assert!(!state.state_watch().has_subscribers());

    let hello = serde_json::json!({
        "type": "hello",
        "id": "h-auth",
        "payload": {
            "protocol_version": CURRENT_PROTOCOL_VERSION,
            "device_id": "dev-auth",
            "client_name": "Auth Phone"
        }
    });
    client
        .send(Message::Text(hello.to_string().into()))
        .await
        .unwrap();
    let welcome = client
        .next()
        .await
        .expect("expected welcome")
        .expect("valid ws frame");
    let welcome_json: serde_json::Value = serde_json::from_str(welcome.to_text().unwrap()).unwrap();
    assert_eq!(welcome_json["type"], "welcome");
    assert_eq!(state.event_tx().receiver_count(), 1);
    assert!(state.state_watch().has_subscribers());

    let evt = WireMessage {
        msg_type: "event".to_string(),
        id: None,
        payload: Some(serde_json::json!({ "event_type": "test_event", "data": { "ok": true } })),
    };
    state.event_tx().send(evt).unwrap();
    let rx_msg = client
        .next()
        .await
        .expect("expected event")
        .expect("valid ws frame");
    let rx_json: serde_json::Value = serde_json::from_str(rx_msg.to_text().unwrap()).unwrap();
    assert_eq!(rx_json["type"], "event");
    assert_eq!(rx_json["payload"]["event_type"], "test_event");

    let _ = client.close(None).await;
    server_task.await.unwrap();
    assert_eq!(state.event_tx().receiver_count(), 0);
    assert!(!state.state_watch().has_subscribers());
    let _ = std::fs::remove_dir_all(&temp_dir);
}

#[tokio::test]
async fn test_unauth_ping_rejected_and_closes_socket() {
    let state = make_test_state(
        Config::default(),
        PathBuf::from("/tmp"),
        TrustedDevices::default(),
    );
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let server_state = Arc::clone(&state);
    let server_task = tokio::spawn(async move {
        let (stream, peer) = listener.accept().await.unwrap();
        let mut auth_id = None;
        let _ = run_ws_session(
            MaybeTlsStream::Plain(stream),
            peer,
            server_state,
            "test-session",
            &mut auth_id,
            None,
        )
        .await;
    });

    let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}"))
        .await
        .unwrap();
    let ping = serde_json::json!({ "type": "ping", "id": "p-unauth" });
    client
        .send(Message::Text(ping.to_string().into()))
        .await
        .unwrap();

    let err_msg = client
        .next()
        .await
        .expect("expected auth_error")
        .expect("valid ws frame");
    let err_json: serde_json::Value = serde_json::from_str(err_msg.to_text().unwrap()).unwrap();
    assert_eq!(err_json["type"], "auth_error");
    assert_eq!(err_json["payload"]["code"], "UNAUTHORIZED");

    match client.next().await {
        None | Some(Ok(Message::Close(_))) => {}
        other => panic!("expected socket close after unauth ping, got {other:?}"),
    }

    server_task.await.unwrap();
}

#[tokio::test]
async fn test_reload_trusted_devices_keeps_old_mtime_on_parse_failure() {
    let temp_dir = std::env::temp_dir().join(format!("mconnect-mtime-test-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&temp_dir).unwrap();
    let trusted_path = temp_dir.join(TrustedDevices::FILE_NAME);

    let mut trusted = TrustedDevices::default();
    trusted.add_or_update(PairedDevice {
        device_id: "dev-keep".to_string(),
        device_name: "Keep Phone".to_string(),
        client_cert_fingerprint_sha256: "CC:DD:EE".to_string(),
        paired_at_unix_secs: 1000,
    });
    trusted.save(&trusted_path).unwrap();
    let initial_mtime = std::fs::metadata(&trusted_path).unwrap().modified().unwrap();

    let state = make_test_state(Config::default(), temp_dir.clone(), trusted);
    *state.last_trusted_mtime.lock().await = Some(initial_mtime);

    tokio::time::sleep(Duration::from_millis(50)).await;
    std::fs::write(&trusted_path, "this is not valid toml = [[[").unwrap();
    assert!(state.reload_trusted_if_modified().await.is_empty());
    assert_eq!(*state.last_trusted_mtime.lock().await, Some(initial_mtime));
    assert!(state.trusted.lock().await.is_trusted("dev-keep", "CC:DD:EE"));

    TrustedDevices::default().save(&trusted_path).unwrap();
    let revoked2 = state.reload_trusted_if_modified().await;
    assert_eq!(revoked2, vec!["dev-keep".to_string()]);
    assert!(!state.trusted.lock().await.is_trusted("dev-keep", "CC:DD:EE"));

    let _ = std::fs::remove_dir_all(&temp_dir);
}

#[tokio::test]
async fn test_control_socket_rejects_invalid_json_and_times_out() {
    let state = make_test_state(
        Config::default(),
        PathBuf::from("/tmp"),
        TrustedDevices::default(),
    );
    let (server_stream, client_stream) = UnixStream::pair().unwrap();
    let task = tokio::spawn(handle_control_client(
        server_stream,
        Arc::clone(&state),
        Duration::from_millis(120),
    ));

    let (reader, mut writer) = client_stream.into_split();
    let mut lines = BufReader::new(reader).lines();

    writer.write_all(b"{bad json\n").await.unwrap();
    let err_line = lines.next_line().await.unwrap().expect("expected error line");
    let err_json: serde_json::Value = serde_json::from_str(&err_line).unwrap();
    assert_eq!(err_json["status"], "error");
    assert_eq!(err_json["message"], "Invalid JSON request");

    writer
        .write_all(b"{\"action\":\"list_pending\"}\n")
        .await
        .unwrap();
    let ok_line = lines.next_line().await.unwrap().expect("expected ok line");
    let ok_json: serde_json::Value = serde_json::from_str(&ok_line).unwrap();
    assert_eq!(ok_json["status"], "ok");

    let timeout_line = lines
        .next_line()
        .await
        .unwrap()
        .expect("expected timeout line");
    let timeout_json: serde_json::Value = serde_json::from_str(&timeout_line).unwrap();
    assert_eq!(timeout_json["status"], "error");
    assert_eq!(timeout_json["message"], "Read timeout");
    assert!(lines.next_line().await.unwrap().is_none());

    task.await.unwrap();
}

#[tokio::test]
async fn test_control_socket_pair_start_status_cancel() {
    let state = make_test_state(
        Config::default(),
        PathBuf::from("/tmp"),
        TrustedDevices::default(),
    );
    let (server_stream, client_stream) = UnixStream::pair().unwrap();
    let task = tokio::spawn(handle_control_client(
        server_stream,
        Arc::clone(&state),
        Duration::from_secs(2),
    ));

    let (reader, mut writer) = client_stream.into_split();
    let mut lines = BufReader::new(reader).lines();

    writer
        .write_all(b"{\"action\":\"pair_start\",\"timeout_secs\":60}\n")
        .await
        .unwrap();
    let start: serde_json::Value =
        serde_json::from_str(&lines.next_line().await.unwrap().unwrap()).unwrap();
    assert_eq!(start["status"], "ok");
    assert!(!start["pairing_token"].as_str().unwrap_or("").is_empty());

    writer
        .write_all(b"{\"action\":\"pair_status\"}\n")
        .await
        .unwrap();
    let status: serde_json::Value =
        serde_json::from_str(&lines.next_line().await.unwrap().unwrap()).unwrap();
    assert_eq!(status["active"], true);
    assert!(status["active_pairing"].get("pairing_token").is_none());

    writer
        .write_all(b"{\"action\":\"pair_cancel\"}\n")
        .await
        .unwrap();
    let cancel: serde_json::Value =
        serde_json::from_str(&lines.next_line().await.unwrap().unwrap()).unwrap();
    assert_eq!(cancel["status"], "ok");
    assert!(state.active_pairing.lock().await.is_none());

    drop(writer);
    task.await.unwrap();
}

#[tokio::test]
async fn test_control_socket_devices_revoke_disconnects_live_session() {
    let temp_dir = std::env::temp_dir().join(format!("mconnect-ipc-revoke-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&temp_dir).unwrap();

    let mut trusted = TrustedDevices::default();
    trusted.add_or_update(PairedDevice {
        device_id: "dev-live".to_string(),
        device_name: "Live Phone".to_string(),
        client_cert_fingerprint_sha256: "FF:EE:DD".to_string(),
        paired_at_unix_secs: 1000,
    });
    let state = make_test_state(Config::default(), temp_dir.clone(), trusted);

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let ws_state = Arc::clone(&state);
    let ws_task = tokio::spawn(async move {
        let (stream, peer) = listener.accept().await.unwrap();
        let mut auth_id = Some("dev-live".to_string());
        let _ = run_ws_session(
            MaybeTlsStream::Plain(stream),
            peer,
            ws_state,
            "sess-live",
            &mut auth_id,
            Some("FF:EE:DD"),
        )
        .await;
    });

    let (mut ws_client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}"))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(30)).await;

    let (ctrl_server, ctrl_client) = UnixStream::pair().unwrap();
    let ctrl_task = tokio::spawn(handle_control_client(
        ctrl_server,
        Arc::clone(&state),
        Duration::from_secs(2),
    ));
    let (reader, mut writer) = ctrl_client.into_split();
    let mut lines = BufReader::new(reader).lines();

    writer
        .write_all(b"{\"action\":\"devices_revoke\",\"device_id\":\"dev-live\"}\n")
        .await
        .unwrap();
    let revoke: serde_json::Value =
        serde_json::from_str(&lines.next_line().await.unwrap().unwrap()).unwrap();
    assert_eq!(revoke["status"], "ok");
    assert_eq!(revoke["success"], true);

    let err_msg = tokio::time::timeout(Duration::from_secs(2), ws_client.next())
        .await
        .expect("revoked WS client should disconnect immediately")
        .expect("expected REVOKED frame")
        .expect("valid WS frame");
    let err_json: serde_json::Value = serde_json::from_str(err_msg.to_text().unwrap()).unwrap();
    assert_eq!(err_json["type"], "auth_error");
    assert_eq!(err_json["payload"]["code"], "REVOKED");

    drop(writer);
    ctrl_task.await.unwrap();
    ws_task.await.unwrap();
    let _ = std::fs::remove_dir_all(&temp_dir);
}

#[tokio::test]
async fn test_ws_session_recovers_state_after_broadcast_lag() {
    let state = make_test_state(
        Config::default(),
        PathBuf::from("/tmp"),
        TrustedDevices::default(),
    );
    state.state_watch().publish_obs(ObsState {
        is_running: true,
        current_scene: Some("ResyncScene".to_string()),
        ..Default::default()
    });

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let ws_state = Arc::clone(&state);
    let ws_task = tokio::spawn(async move {
        let (stream, peer) = listener.accept().await.unwrap();
        let mut auth_id = Some("dev-lag".to_string());
        let _ = run_ws_session(
            MaybeTlsStream::Plain(stream),
            peer,
            ws_state,
            "sess-lag",
            &mut auth_id,
            None,
        )
        .await;
    });

    let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}"))
        .await
        .unwrap();

    // Consume initial snapshot flushed on session entry
    let initial = client.next().await.unwrap().unwrap();
    let init_json: serde_json::Value = serde_json::from_str(initial.to_text().unwrap()).unwrap();
    assert_eq!(init_json["payload"]["event_type"], "obs_state");

    // Overflow the 64-slot broadcast ring to trigger RecvError::Lagged
    for i in 0..100 {
        let _ = state.event_tx().send(WireMessage {
            msg_type: "event".to_string(),
            id: None,
            payload: Some(serde_json::json!({ "event_type": "burst", "data": { "i": i } })),
        });
    }

    let mut saw_obs_resync = false;
    for _ in 0..110 {
        if let Ok(Some(Ok(msg))) =
            tokio::time::timeout(Duration::from_millis(500), client.next()).await
        {
            if let Ok(json) = serde_json::from_str::<serde_json::Value>(msg.to_text().unwrap()) {
                if json["payload"]["event_type"] == "obs_state"
                    && json["payload"]["data"]["current_scene"] == "ResyncScene"
                {
                    saw_obs_resync = true;
                    break;
                }
            }
        } else {
            break;
        }
    }
    assert!(saw_obs_resync, "expected watch snapshot resync after broadcast lag");

    let _ = client.close(None).await;
    ws_task.await.unwrap();
}

#[tokio::test]
async fn test_clipboard_get_returns_structured_data() {
    let result = WireMessage::command_result_with_data(
        Some("clip-get-1".to_string()),
        "clipboard_get",
        true,
        "Clipboard retrieved",
        Some(serde_json::json!({ "text": "hello", "timestamp": 1715421235000u64 })),
    );
    let json = serde_json::to_value(&result).unwrap();
    assert_eq!(json["type"], "result");
    assert_eq!(json["id"], "clip-get-1");
    assert_eq!(json["payload"]["action"], "clipboard_get");
    assert_eq!(json["payload"]["success"], true);
    assert_eq!(json["payload"]["message"], "Clipboard retrieved");
    assert_eq!(json["payload"]["data"]["text"], "hello");
    assert_eq!(json["payload"]["data"]["timestamp"], 1715421235000u64);

    let without_data = WireMessage::command_result(
        Some("cmd-1".to_string()),
        "audio_mute_toggle",
        true,
        "Toggled",
    );
    let json_plain = serde_json::to_value(&without_data).unwrap();
    assert!(json_plain["payload"].get("data").is_none());
}

#[tokio::test]
async fn test_hello_rejects_missing_cert_and_spoofed_device_id() {
    let mut trusted = TrustedDevices::default();
    trusted.add_or_update(PairedDevice {
        device_id: "real-phone".to_string(),
        device_name: "Real Phone".to_string(),
        client_cert_fingerprint_sha256: "11:22:33:44".to_string(),
        paired_at_unix_secs: 1000,
    });
    let state = make_test_state(Config::default(), PathBuf::from("/tmp"), trusted);

    // 1. Missing client cert -> CLIENT_CERT_REQUIRED
    let listener1 = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr1 = listener1.local_addr().unwrap();
    let s1 = Arc::clone(&state);
    let t1 = tokio::spawn(async move {
        let (stream, peer) = listener1.accept().await.unwrap();
        let mut auth_id = None;
        let _ = run_ws_session(MaybeTlsStream::Plain(stream), peer, s1, "s1", &mut auth_id, None).await;
    });
    let (mut c1, _) = tokio_tungstenite::connect_async(format!("ws://{addr1}")).await.unwrap();
    let hello = serde_json::json!({
        "type": "hello",
        "id": "h1",
        "payload": {
            "protocol_version": CURRENT_PROTOCOL_VERSION,
            "device_id": "real-phone",
            "client_name": "Attacker"
        }
    });
    c1.send(Message::Text(hello.to_string().into())).await.unwrap();
    let err1: serde_json::Value = serde_json::from_str(c1.next().await.unwrap().unwrap().to_text().unwrap()).unwrap();
    assert_eq!(err1["type"], "auth_error");
    assert_eq!(err1["payload"]["code"], "CLIENT_CERT_REQUIRED");
    t1.await.unwrap();

    // 2. Different client cert claiming real-phone's device_id -> CERT_MISMATCH
    let listener2 = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr2 = listener2.local_addr().unwrap();
    let s2 = Arc::clone(&state);
    let t2 = tokio::spawn(async move {
        let (stream, peer) = listener2.accept().await.unwrap();
        let mut auth_id = None;
        let _ = run_ws_session(MaybeTlsStream::Plain(stream), peer, s2, "s2", &mut auth_id, Some("99:88:77:66")).await;
    });
    let (mut c2, _) = tokio_tungstenite::connect_async(format!("ws://{addr2}")).await.unwrap();
    c2.send(Message::Text(hello.to_string().into())).await.unwrap();
    let err2: serde_json::Value = serde_json::from_str(c2.next().await.unwrap().unwrap().to_text().unwrap()).unwrap();
    assert_eq!(err2["type"], "auth_error");
    assert_eq!(err2["payload"]["code"], "CERT_MISMATCH");
    t2.await.unwrap();
}

#[tokio::test]
async fn test_pair_request_pins_cert_without_storing_bearer_tokens() {
    let temp_dir = std::env::temp_dir().join(format!("mconnect-pair-mtls-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&temp_dir).unwrap();

    let mut config = Config::default();
    config.security.require_approval = false;
    let state = make_test_state(config, temp_dir.clone(), TrustedDevices::default());
    let session = PairingSession::new(
        "127.0.0.1:0".to_string(),
        Uuid::new_v4(),
        "daemon-mtls".to_string(),
        60,
        None,
    );
    let pairing_token = session.payload.pairing_token.clone();
    *state.active_pairing.lock().await = Some(session);

    let cert_fp = "DE:AD:BE:EF:00:11:22:33";
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let s = Arc::clone(&state);
    let server_task = tokio::spawn(async move {
        let (stream, peer) = listener.accept().await.unwrap();
        let mut auth_id = None;
        let _ = run_ws_session(
            MaybeTlsStream::Plain(stream),
            peer,
            s,
            "sess-pair",
            &mut auth_id,
            Some(cert_fp),
        )
        .await;
    });

    let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}")).await.unwrap();
    let req = serde_json::json!({
        "type": "pair_request",
        "id": "p-mtls",
        "payload": {
            "pairing_token": pairing_token,
            "device_id": "phone-mtls-1",
            "device_name": "Realme Test"
        }
    });
    client.send(Message::Text(req.to_string().into())).await.unwrap();
    let resp: serde_json::Value = serde_json::from_str(client.next().await.unwrap().unwrap().to_text().unwrap()).unwrap();
    assert_eq!(resp["type"], "pair_response");
    assert_eq!(resp["payload"]["status"], "approved");
    assert_eq!(resp["payload"]["cert_fingerprint_sha256"], cert_fp);
    assert!(resp["payload"].get("permanent_token").is_none());

    let welcome: serde_json::Value = serde_json::from_str(client.next().await.unwrap().unwrap().to_text().unwrap()).unwrap();
    assert_eq!(welcome["type"], "welcome");
    assert_eq!(welcome["payload"]["protocol_version"], CURRENT_PROTOCOL_VERSION);

    // Ensure disk file contains fingerprint and ZERO bearer tokens
    let disk_toml = std::fs::read_to_string(temp_dir.join(TrustedDevices::FILE_NAME)).unwrap();
    assert!(disk_toml.contains(cert_fp));
    assert!(!disk_toml.contains("auth_token"));
    assert!(!disk_toml.contains("permanent_token"));

    // Verify control socket devices_list leaks zero secret tokens
    let (ctrl_server, ctrl_client) = UnixStream::pair().unwrap();
    let ctrl_task = tokio::spawn(handle_control_client(
        ctrl_server,
        Arc::clone(&state),
        Duration::from_secs(2),
    ));
    let (reader, mut writer) = ctrl_client.into_split();
    let mut lines = BufReader::new(reader).lines();
    writer.write_all(b"{\"action\":\"devices_list\"}\n").await.unwrap();
    let dev_resp: serde_json::Value = serde_json::from_str(&lines.next_line().await.unwrap().unwrap()).unwrap();
    assert_eq!(dev_resp["devices"][0]["client_cert_fingerprint_sha256"], cert_fp);
    assert!(dev_resp["devices"][0].get("auth_token").is_none());

    drop(writer);
    let _ = client.close(None).await;
    ctrl_task.await.unwrap();
    server_task.await.unwrap();
    let _ = std::fs::remove_dir_all(&temp_dir);
}

#[test]
fn test_accept_error_classification_and_bounded_backoff() {
    // Resource exhaustion: back off, never fatal.
    for code in [libc::EMFILE, libc::ENFILE, libc::ENOMEM, libc::ENOBUFS] {
        assert_eq!(
            classify_accept_error(&std::io::Error::from_raw_os_error(code)),
            AcceptErrorAction::Backoff,
            "os error {code} must back off and continue"
        );
    }

    // Transient per-connection errors: continue immediately.
    for kind in [
        std::io::ErrorKind::Interrupted,
        std::io::ErrorKind::WouldBlock,
        std::io::ErrorKind::ConnectionAborted,
        std::io::ErrorKind::ConnectionReset,
        std::io::ErrorKind::TimedOut,
        std::io::ErrorKind::BrokenPipe,
        std::io::ErrorKind::NotConnected,
    ] {
        assert_eq!(
            classify_accept_error(&std::io::Error::new(kind, "transient")),
            AcceptErrorAction::Continue,
            "kind {kind:?} must continue serving"
        );
    }

    // Unknown/unclassified errors keep the listener alive (conservative).
    assert_eq!(
        classify_accept_error(&std::io::Error::new(std::io::ErrorKind::Other, "unknown")),
        AcceptErrorAction::Continue
    );

    // Only listener-level failures are fatal.
    for code in [libc::EBADF, libc::ENOTSOCK, libc::EINVAL, libc::EOPNOTSUPP] {
        assert_eq!(
            classify_accept_error(&std::io::Error::from_raw_os_error(code)),
            AcceptErrorAction::Fatal,
            "os error {code} must be fatal"
        );
    }

    // Backoff grows monotonically and is bounded.
    let d1 = accept_backoff_delay(1);
    let d2 = accept_backoff_delay(2);
    let d3 = accept_backoff_delay(3);
    assert_eq!(d1, Duration::from_millis(25));
    assert!(d2 > d1);
    assert!(d3 > d2);
    for n in 1..=100u32 {
        assert!(accept_backoff_delay(n) <= Duration::from_millis(500));
    }
    assert!(accept_backoff_delay(u32::MAX) <= Duration::from_millis(500));

    // Handshake bounds and the pre-auth cap are the documented values.
    assert_eq!(TLS_HANDSHAKE_TIMEOUT, Duration::from_secs(10));
    assert_eq!(WS_HANDSHAKE_TIMEOUT, Duration::from_secs(10));
    assert_eq!(MAX_PREAUTH_CONNECTIONS, 64);
}

#[tokio::test]
async fn test_tls_handshake_timeout_drops_idle_client() {
    let temp_dir = std::env::temp_dir().join(format!("mconnect-tls-timeout-{}", Uuid::new_v4()));
    std::fs::create_dir_all(&temp_dir).unwrap();
    let ident = crate::tls::load_or_generate_tls_identity(&temp_dir, "timeout-test").unwrap();
    let acceptor = tokio_rustls::TlsAcceptor::from(ident.server_config);

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();

    let server = tokio::spawn(async move {
        let (stream, _) = listener.accept().await.unwrap();
        let started = std::time::Instant::now();
        let res = accept_tls_with_timeout(acceptor, stream, Duration::from_millis(150)).await;
        let elapsed = started.elapsed();
        let timed_out = res
            .map(|_| false)
            .unwrap_or_else(|e| is_handshake_timeout(e.as_ref()));
        (timed_out, elapsed)
    });

    // Idle client: TCP connect succeeds, but it never sends a TLS ClientHello.
    let mut client = tokio::net::TcpStream::connect(addr).await.unwrap();
    let (timed_out, elapsed) = server.await.unwrap();
    assert!(timed_out, "expected TLS handshake timeout error");
    assert!(
        elapsed >= Duration::from_millis(140) && elapsed < Duration::from_secs(3),
        "handshake timeout took {elapsed:?}"
    );

    // The server dropped the stream on timeout, so the idle client observes a closed socket.
    let mut buf = [0u8; 1];
    match tokio::time::timeout(Duration::from_secs(2), client.read(&mut buf)).await {
        Ok(Ok(0)) | Ok(Err(_)) => {}
        other => panic!("expected idle client to see closed connection, got {other:?}"),
    }

    let _ = std::fs::remove_dir_all(&temp_dir);
}

#[tokio::test]
async fn test_ws_handshake_timeout_drops_idle_client() {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();

    let server = tokio::spawn(async move {
        let (stream, _) = listener.accept().await.unwrap();
        let mut ws_config =
            tokio_tungstenite::tungstenite::protocol::WebSocketConfig::default();
        ws_config.max_message_size = Some(65_536);
        ws_config.max_frame_size = Some(65_536);
        let started = std::time::Instant::now();
        let res = accept_ws_with_timeout(
            MaybeTlsStream::Plain(stream),
            ws_config,
            Duration::from_millis(150),
        )
        .await;
        let elapsed = started.elapsed();
        let timed_out = res
            .map(|_| false)
            .unwrap_or_else(|e| is_handshake_timeout(e.as_ref()));
        (timed_out, elapsed)
    });

    // Idle client: TCP connect succeeds, but it never sends the HTTP Upgrade request.
    let mut client = tokio::net::TcpStream::connect(addr).await.unwrap();
    let (timed_out, elapsed) = server.await.unwrap();
    assert!(timed_out, "expected WebSocket handshake timeout error");
    assert!(
        elapsed >= Duration::from_millis(140) && elapsed < Duration::from_secs(3),
        "handshake timeout took {elapsed:?}"
    );

    let mut buf = [0u8; 1];
    match tokio::time::timeout(Duration::from_secs(2), client.read(&mut buf)).await {
        Ok(Ok(0)) | Ok(Err(_)) => {}
        other => panic!("expected idle client to see closed connection, got {other:?}"),
    }
}

#[tokio::test]
async fn test_preauth_cap_rejects_excess_and_releases_permit_on_disconnect() {
    let state = make_test_state(
        Config::default(),
        PathBuf::from("/tmp"),
        TrustedDevices::default(),
    );
    let limiter = Arc::new(Semaphore::new(1));

    let permit = try_acquire_preauth_permit(&limiter).expect("first pre-auth permit");
    assert!(
        try_acquire_preauth_permit(&limiter).is_none(),
        "excess connection must be rejected while the cap is exhausted"
    );

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let server_state = Arc::clone(&state);
    let server_task = tokio::spawn(async move {
        let (stream, peer) = listener.accept().await.unwrap();
        let mut auth_id = None;
        let _ = run_ws_session_with_permit(
            MaybeTlsStream::Plain(stream),
            peer,
            server_state,
            "sess-cap-unauth",
            &mut auth_id,
            None,
            Some(permit),
        )
        .await;
    });

    let (client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}"))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(50)).await;
    assert!(
        try_acquire_preauth_permit(&limiter).is_none(),
        "permit must stay held while the connection is unauthenticated"
    );

    // Abrupt disconnect before authentication: the permit is released on the early-return path.
    drop(client);
    tokio::time::timeout(Duration::from_secs(2), server_task)
        .await
        .expect("session task must exit when the unauthenticated client disconnects")
        .unwrap();
    assert!(
        try_acquire_preauth_permit(&limiter).is_some(),
        "permit must be released when an unauthenticated connection disconnects"
    );
}

#[tokio::test]
async fn test_preauth_permit_is_released_once_authenticated() {
    let mut trusted = TrustedDevices::default();
    trusted.add_or_update(PairedDevice {
        device_id: "dev-cap".to_string(),
        device_name: "Cap Phone".to_string(),
        client_cert_fingerprint_sha256: "AA:BB:CC:DD".to_string(),
        paired_at_unix_secs: 1000,
    });
    let state = make_test_state(Config::default(), PathBuf::from("/tmp"), trusted);
    let limiter = Arc::new(Semaphore::new(1));
    let permit = try_acquire_preauth_permit(&limiter).expect("first pre-auth permit");
    assert!(try_acquire_preauth_permit(&limiter).is_none());

    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    let server_state = Arc::clone(&state);
    let server_task = tokio::spawn(async move {
        let (stream, peer) = listener.accept().await.unwrap();
        let mut auth_id = None;
        let _ = run_ws_session_with_permit(
            MaybeTlsStream::Plain(stream),
            peer,
            server_state,
            "sess-cap-auth",
            &mut auth_id,
            Some("AA:BB:CC:DD"),
            Some(permit),
        )
        .await;
        auth_id
    });

    let (mut client, _) = tokio_tungstenite::connect_async(format!("ws://{addr}"))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(50)).await;
    assert!(try_acquire_preauth_permit(&limiter).is_none());

    let hello = serde_json::json!({
        "type": "hello",
        "id": "h-cap",
        "payload": {
            "protocol_version": CURRENT_PROTOCOL_VERSION,
            "device_id": "dev-cap",
            "client_name": "Cap Phone"
        }
    });
    client
        .send(Message::Text(hello.to_string().into()))
        .await
        .unwrap();
    let welcome = client
        .next()
        .await
        .expect("expected welcome")
        .expect("valid ws frame");
    let welcome_json: serde_json::Value =
        serde_json::from_str(welcome.to_text().unwrap()).unwrap();
    assert_eq!(welcome_json["type"], "welcome");

    // Authenticated: the permit is released while the session stays connected.
    assert!(
        try_acquire_preauth_permit(&limiter).is_some(),
        "permit must be released once authentication completes"
    );

    let _ = client.close(None).await;
    let auth_id = tokio::time::timeout(Duration::from_secs(2), server_task)
        .await
        .expect("authenticated session must end on close")
        .unwrap();
    assert_eq!(auth_id.as_deref(), Some("dev-cap"));
}

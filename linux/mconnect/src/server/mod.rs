mod auth;
mod control;
mod session;

#[cfg(test)]
mod tests;

use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use thiserror::Error;
use tokio::net::TcpListener;
use tokio::sync::{broadcast, OwnedSemaphorePermit, Semaphore};
use tracing::{error, info, warn};

use crate::app_state::AppState;
use crate::channels::{DaemonChannels, StateWatchers};
use crate::config::Config;
use crate::identity::DeviceIdentity;
use crate::pairing::TrustedDevices;
use crate::protocol::WireMessage;
use crate::runtime_state::RuntimeState;

pub use control::CONTROL_SOCKET_READ_TIMEOUT;

/// Upper bound for the TLS handshake (ClientHello + certificate exchange) before the WebSocket
/// upgrade begins. Mirrors `session::WS_AUTH_TIMEOUT` so no unauthenticated peer can park an fd
/// indefinitely.
pub(crate) const TLS_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);

/// Maximum number of concurrently admitted connections that have not authenticated yet
/// (TLS handshake + WebSocket handshake + pre-auth `hello`/`pair_request`). Excess connections
/// are dropped immediately instead of queuing.
pub(crate) const MAX_PREAUTH_CONNECTIONS: usize = 64;

const ACCEPT_BACKOFF_INITIAL: Duration = Duration::from_millis(25);
const ACCEPT_BACKOFF_MAX: Duration = Duration::from_millis(500);

#[derive(Debug, Error)]
pub enum ServerError {
    #[error("I/O error binding TCP server: {0}")]
    Io(#[from] std::io::Error),
    #[error("TLS initialization failed: {0}")]
    Tls(String),
}

/// What the accept loop should do with an `accept()` error.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum AcceptErrorAction {
    /// Transient error for this connection attempt; keep serving immediately.
    Continue,
    /// Resource exhaustion (fd/memory exhaustion); back off briefly, then keep serving.
    Backoff,
    /// Unrecoverable listener error; stop the accept loop.
    Fatal,
}

/// Classifies an `accept()` error so transient/resource-exhaustion failures never terminate the
/// server. Only errors that indicate the listener itself is unusable are treated as fatal.
pub(crate) fn classify_accept_error(err: &std::io::Error) -> AcceptErrorAction {
    if let Some(code) = err.raw_os_error() {
        // File-descriptor / memory exhaustion: retry after a bounded backoff.
        if matches!(code, libc::EMFILE | libc::ENFILE | libc::ENOMEM | libc::ENOBUFS) {
            return AcceptErrorAction::Backoff;
        }
        // Listener is no longer a valid listening socket.
        if matches!(code, libc::EBADF | libc::ENOTSOCK | libc::EINVAL | libc::EOPNOTSUPP) {
            return AcceptErrorAction::Fatal;
        }
    }

    match err.kind() {
        std::io::ErrorKind::Interrupted
        | std::io::ErrorKind::WouldBlock
        | std::io::ErrorKind::ConnectionAborted
        | std::io::ErrorKind::ConnectionReset
        | std::io::ErrorKind::TimedOut
        | std::io::ErrorKind::BrokenPipe
        | std::io::ErrorKind::NotConnected => AcceptErrorAction::Continue,
        std::io::ErrorKind::PermissionDenied | std::io::ErrorKind::AddrNotAvailable => {
            AcceptErrorAction::Fatal
        }
        // Unknown transient errors: err on the side of keeping the listener alive.
        _ => AcceptErrorAction::Continue,
    }
}

/// Exponentially growing, bounded backoff for consecutive accept failures.
pub(crate) fn accept_backoff_delay(consecutive_failures: u32) -> Duration {
    let shift = consecutive_failures.saturating_sub(1).min(5);
    ACCEPT_BACKOFF_INITIAL
        .saturating_mul(1u32 << shift)
        .min(ACCEPT_BACKOFF_MAX)
}

/// Takes a pre-authentication connection permit if one is available. Returns `None` when the
/// concurrent pre-auth cap is exhausted so the caller can drop the socket immediately.
pub(crate) fn try_acquire_preauth_permit(
    limiter: &Arc<Semaphore>,
) -> Option<OwnedSemaphorePermit> {
    Arc::clone(limiter).try_acquire_owned().ok()
}

/// Runs the TLS handshake bounded by `timeout`; a timed-out future is dropped together with the
/// underlying TCP stream, closing the socket.
pub(crate) async fn accept_tls_with_timeout(
    acceptor: tokio_rustls::TlsAcceptor,
    stream: tokio::net::TcpStream,
    timeout: Duration,
) -> Result<tokio_rustls::server::TlsStream<tokio::net::TcpStream>, Box<dyn std::error::Error + Send + Sync>>
{
    match tokio::time::timeout(timeout, acceptor.accept(stream)).await {
        Ok(Ok(tls_stream)) => Ok(tls_stream),
        Ok(Err(e)) => Err(Box::new(e)),
        Err(_) => Err(Box::new(std::io::Error::new(
            std::io::ErrorKind::TimedOut,
            "TLS handshake timed out",
        ))),
    }
}

/// Returns true when a boxed error produced by a handshake timeout carries `ErrorKind::TimedOut`.
pub(crate) fn is_handshake_timeout(
    err: &(dyn std::error::Error + Send + Sync + 'static),
) -> bool {
    err.downcast_ref::<std::io::Error>()
        .is_some_and(|io| io.kind() == std::io::ErrorKind::TimedOut)
}

/// Validates whether a peer IP belongs to a private LAN, link-local, or loopback network.
pub fn is_trusted_peer_ip(ip: &IpAddr) -> bool {
    match ip {
        IpAddr::V4(ipv4) => ipv4.is_loopback() || ipv4.is_private() || ipv4.is_link_local(),
        IpAddr::V6(ipv6) => {
            if let Some(v4) = ipv6.to_ipv4_mapped() {
                v4.is_loopback() || v4.is_private() || v4.is_link_local()
            } else {
                ipv6.is_loopback() || ipv6.is_unicast_link_local() || ipv6.is_unique_local()
            }
        }
    }
}

pub enum MaybeTlsStream {
    Plain(tokio::net::TcpStream),
    Tls(tokio_rustls::server::TlsStream<tokio::net::TcpStream>),
}

impl tokio::io::AsyncRead for MaybeTlsStream {
    fn poll_read(
        self: std::pin::Pin<&mut Self>,
        cx: &mut std::task::Context<'_>,
        buf: &mut tokio::io::ReadBuf<'_>,
    ) -> std::task::Poll<std::io::Result<()>> {
        match self.get_mut() {
            MaybeTlsStream::Plain(s) => std::pin::Pin::new(s).poll_read(cx, buf),
            MaybeTlsStream::Tls(s) => std::pin::Pin::new(s).poll_read(cx, buf),
        }
    }
}

impl tokio::io::AsyncWrite for MaybeTlsStream {
    fn poll_write(
        self: std::pin::Pin<&mut Self>,
        cx: &mut std::task::Context<'_>,
        buf: &[u8],
    ) -> std::task::Poll<std::io::Result<usize>> {
        match self.get_mut() {
            MaybeTlsStream::Plain(s) => std::pin::Pin::new(s).poll_write(cx, buf),
            MaybeTlsStream::Tls(s) => std::pin::Pin::new(s).poll_write(cx, buf),
        }
    }

    fn poll_flush(
        self: std::pin::Pin<&mut Self>,
        cx: &mut std::task::Context<'_>,
    ) -> std::task::Poll<std::io::Result<()>> {
        match self.get_mut() {
            MaybeTlsStream::Plain(s) => std::pin::Pin::new(s).poll_flush(cx),
            MaybeTlsStream::Tls(s) => std::pin::Pin::new(s).poll_flush(cx),
        }
    }

    fn poll_shutdown(
        self: std::pin::Pin<&mut Self>,
        cx: &mut std::task::Context<'_>,
    ) -> std::task::Poll<std::io::Result<()>> {
        match self.get_mut() {
            MaybeTlsStream::Plain(s) => std::pin::Pin::new(s).poll_shutdown(cx),
            MaybeTlsStream::Tls(s) => std::pin::Pin::new(s).poll_shutdown(cx),
        }
    }
}

pub struct DeckServer {
    state: Arc<AppState>,
    listener: TcpListener,
}

impl DeckServer {
    pub async fn bind(
        config: Arc<Config>,
        identity: Arc<DeviceIdentity>,
        config_dir: PathBuf,
        runtime: RuntimeState,
    ) -> Result<Self, ServerError> {
        let (tls_acceptor, cert_fingerprint) = if config.server.tls_enabled {
            let ident = crate::tls::load_or_generate_tls_identity(
                &config_dir,
                &config.device.resolved_name(),
            )
            .map_err(|e| ServerError::Tls(e.to_string()))?;
            info!(
                fingerprint = %ident.cert_fingerprint_sha256,
                "TLS encryption active; certificate fingerprint loaded"
            );
            let acceptor = tokio_rustls::TlsAcceptor::from(ident.server_config);
            (Some(acceptor), Some(ident.cert_fingerprint_sha256))
        } else {
            (None, None)
        };

        let bind_addr = format!("{}:{}", config.server.bind_address, config.server.port);
        let listener = TcpListener::bind(&bind_addr).await?;

        let (trusted, trusted_path) = TrustedDevices::load_or_create(&config_dir).unwrap_or_default();
        let mtime = std::fs::metadata(&trusted_path)
            .ok()
            .and_then(|m| m.modified().ok());

        let state = Arc::new(AppState::new(
            identity,
            config,
            config_dir,
            runtime,
            DaemonChannels::new(),
            trusted,
            mtime,
            tls_acceptor.clone(),
            cert_fingerprint,
        ));
        state.camera.set_tls_acceptor(tls_acceptor);
        state.camera.set_server_config(
            state.config.server.bind_address.clone(),
            state.config.server.port,
            state.config.server.tls_enabled,
        );

        info!(address = %bind_addr, "WebSocket server listening");

        Ok(Self { state, listener })
    }

    pub fn event_sender(&self) -> broadcast::Sender<WireMessage> {
        self.state.event_tx().clone()
    }

    pub fn state_watchers(&self) -> StateWatchers {
        self.state.state_watch().clone()
    }

    #[allow(dead_code)]
    pub fn state(&self) -> Arc<AppState> {
        Arc::clone(&self.state)
    }

    pub async fn run(self) {
        // Spawn background control socket for CLI / IPC pairing, revocation, and control.
        let control_state = Arc::clone(&self.state);
        tokio::spawn(async move {
            let runtime_dir = crate::runtime_state::resolve_secure_runtime_dir();
            let sock_path = runtime_dir.join("mconnect-control.sock");
            let _ = std::fs::remove_file(&sock_path);
            match tokio::net::UnixListener::bind(&sock_path) {
                Ok(listener) => {
                    #[cfg(unix)]
                    {
                        use std::os::unix::fs::PermissionsExt;
                        let _ = std::fs::set_permissions(
                            &sock_path,
                            std::fs::Permissions::from_mode(0o600),
                        );
                    }
                    info!(path = %sock_path.display(), "Control socket listening");
                    loop {
                        if let Ok((stream, _)) = listener.accept().await {
                            let state_ref = Arc::clone(&control_state);
                            tokio::spawn(control::handle_control_client(
                                stream,
                                state_ref,
                                CONTROL_SOCKET_READ_TIMEOUT,
                            ));
                        }
                    }
                }
                Err(e) => {
                    warn!(error = %e, "Failed to bind mconnect-control.sock; CLI IPC disabled");
                }
            }
        });

        // Bounds concurrent unauthenticated connections (TLS/WS handshake + pre-auth). A permit is
        // held by the connection task until authentication succeeds or the connection ends.
        let preauth_limiter = Arc::new(Semaphore::new(MAX_PREAUTH_CONNECTIONS));
        let mut consecutive_accept_failures: u32 = 0;

        loop {
            match self.listener.accept().await {
                Ok((stream, peer_addr)) => {
                    consecutive_accept_failures = 0;

                    if self.state.config.server.allow_only_private_network
                        && !is_trusted_peer_ip(&peer_addr.ip())
                    {
                        warn!(peer = %peer_addr, "Dropping connection from non-private/non-loopback network interface");
                        continue;
                    }

                    let Some(preauth_permit) = try_acquire_preauth_permit(&preauth_limiter) else {
                        warn!(
                            peer = %peer_addr,
                            limit = MAX_PREAUTH_CONNECTIONS,
                            "Rejecting connection: pre-authentication connection limit reached"
                        );
                        drop(stream);
                        continue;
                    };

                    let state = Arc::clone(&self.state);
                    tokio::spawn(async move {
                        let (maybe_stream, peer_cert_fingerprint) =
                            if let Some(acceptor) = state.tls_acceptor.clone() {
                                match accept_tls_with_timeout(acceptor, stream, TLS_HANDSHAKE_TIMEOUT)
                                    .await
                                {
                                    Ok(tls_stream) => {
                                        let fp = crate::tls::extract_peer_cert_fingerprint(
                                            tls_stream.get_ref().1,
                                        );
                                        (MaybeTlsStream::Tls(tls_stream), fp)
                                    }
                                    Err(e) => {
                                        if is_handshake_timeout(e.as_ref()) {
                                            warn!(
                                                peer = %peer_addr,
                                                timeout_secs = TLS_HANDSHAKE_TIMEOUT.as_secs(),
                                                "TLS handshake timed out; closing connection"
                                            );
                                        } else {
                                            warn!(peer = %peer_addr, error = %e, "TLS handshake failed on WebSocket connection");
                                        }
                                        return;
                                    }
                                }
                            } else {
                                (MaybeTlsStream::Plain(stream), None)
                            };

                        if let Err(e) = session::handle_connection(
                            maybe_stream,
                            peer_addr,
                            state,
                            peer_cert_fingerprint,
                            Some(preauth_permit),
                        )
                        .await
                        {
                            warn!(peer = %peer_addr, error = %e, "Connection closed with error");
                        }
                    });
                }
                Err(e) => {
                    consecutive_accept_failures = consecutive_accept_failures.saturating_add(1);
                    match classify_accept_error(&e) {
                        AcceptErrorAction::Continue => {
                            warn!(error = %e, "TCP accept error (transient); continuing to serve");
                        }
                        AcceptErrorAction::Backoff => {
                            let delay = accept_backoff_delay(consecutive_accept_failures);
                            warn!(
                                error = %e,
                                delay_ms = delay.as_millis() as u64,
                                failures = consecutive_accept_failures,
                                "TCP accept error (resource exhaustion); backing off before retrying"
                            );
                            tokio::time::sleep(delay).await;
                        }
                        AcceptErrorAction::Fatal => {
                            error!(error = %e, "Fatal TCP accept error; stopping accept loop");
                            break;
                        }
                    }
                }
            }
        }
    }
}

mod auth;
mod control;
mod session;

#[cfg(test)]
mod tests;

use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::Arc;

use thiserror::Error;
use tokio::net::TcpListener;
use tokio::sync::broadcast;
use tracing::{error, info, warn};

use crate::app_state::AppState;
use crate::channels::{DaemonChannels, StateWatchers};
use crate::config::Config;
use crate::identity::DeviceIdentity;
use crate::pairing::TrustedDevices;
use crate::protocol::WireMessage;
use crate::runtime_state::RuntimeState;

pub use control::CONTROL_SOCKET_READ_TIMEOUT;

#[derive(Debug, Error)]
pub enum ServerError {
    #[error("I/O error binding TCP server: {0}")]
    Io(#[from] std::io::Error),
    #[error("TLS initialization failed: {0}")]
    Tls(String),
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

        loop {
            match self.listener.accept().await {
                Ok((stream, peer_addr)) => {
                    if self.state.config.server.allow_only_private_network
                        && !is_trusted_peer_ip(&peer_addr.ip())
                    {
                        warn!(peer = %peer_addr, "Dropping connection from non-private/non-loopback network interface");
                        continue;
                    }

                    let state = Arc::clone(&self.state);
                    tokio::spawn(async move {
                        let (maybe_stream, peer_cert_fingerprint) = if let Some(ref acceptor) = state.tls_acceptor {
                            match acceptor.accept(stream).await {
                                Ok(tls_stream) => {
                                    let fp = crate::tls::extract_peer_cert_fingerprint(tls_stream.get_ref().1);
                                    (MaybeTlsStream::Tls(tls_stream), fp)
                                }
                                Err(e) => {
                                    warn!(peer = %peer_addr, error = %e, "TLS handshake failed on WebSocket connection");
                                    return;
                                }
                            }
                        } else {
                            (MaybeTlsStream::Plain(stream), None)
                        };

                        if let Err(e) =
                            session::handle_connection(maybe_stream, peer_addr, state, peer_cert_fingerprint).await
                        {
                            warn!(peer = %peer_addr, error = %e, "Connection closed with error");
                        }
                    });
                }
                Err(e) => {
                    error!(error = %e, "TCP accept error");
                    break;
                }
            }
        }
    }
}

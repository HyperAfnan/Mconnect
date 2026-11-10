use mdns_sd::{Error as MdnsError, ServiceDaemon, ServiceInfo};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;
use thiserror::Error;
use tokio::net::UdpSocket;
use tracing::{debug, error, info, warn};
use uuid::Uuid;

pub const SERVICE_TYPE: &str = "_deck._tcp.local.";
pub const PROTOCOL_VERSION: &str = "1";
pub const UDP_BEACON_INTERVAL_SECS: u64 = 30;

#[derive(Debug, Error)]
pub enum DiscoveryError {
    #[error("mDNS internal error: {0}")]
    Mdns(#[from] MdnsError),
    #[error("UDP discovery error: {0}")]
    Udp(#[from] std::io::Error),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DiscoveryProbe {
    #[serde(rename = "type")]
    pub msg_type: String,
    #[serde(default)]
    pub protocol_version: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct DiscoveryAnnounce {
    #[serde(rename = "type")]
    pub msg_type: String,
    pub protocol_version: String,
    pub daemon_id: Uuid,
    pub device_name: String,
    pub port: u16,
}

pub struct DiscoveryAdvertiser {
    daemon: ServiceDaemon,
    fullname: String,
}

impl DiscoveryAdvertiser {
    pub fn start(
        instance_name: &str,
        port: u16,
        daemon_id: &Uuid,
    ) -> Result<Self, DiscoveryError> {
        let daemon = ServiceDaemon::new()?;

        let mut properties = HashMap::new();
        properties.insert("version".to_string(), PROTOCOL_VERSION.to_string());
        properties.insert("daemon_id".to_string(), daemon_id.to_string());

        // Sanitized host name with trailing dot
        let raw_host = hostname::get()
            .ok()
            .and_then(|h| h.into_string().ok())
            .unwrap_or_else(|| "mconnect-host".to_string());
        let host_name = format!("{}.local.", raw_host.trim_end_matches(".local."));

        let service_info = ServiceInfo::new(
            SERVICE_TYPE,
            instance_name,
            &host_name,
            "", // auto-detect network interfaces
            port,
            properties,
        )?;

        let fullname = service_info.get_fullname().to_string();

        info!(
            service_type = SERVICE_TYPE,
            instance = instance_name,
            port = port,
            fullname = %fullname,
            "Broadcasting mDNS service advertisement"
        );

        daemon.register(service_info)?;

        Ok(Self { daemon, fullname })
    }

    pub fn stop(&self) {
        info!(fullname = %self.fullname, "Unregistering mDNS service advertisement");
        if let Err(e) = self.daemon.unregister(&self.fullname) {
            warn!(error = %e, "Failed to unregister mDNS service cleanly");
        }
        let _ = self.daemon.shutdown();
    }
}

impl Drop for DiscoveryAdvertiser {
    fn drop(&mut self) {
        let _ = self.daemon.unregister(&self.fullname);
    }
}

/// Asynchronous UDP discovery responder and presence beacon.
///
/// Binds to 0.0.0.0 on `port`, answers incoming `discover` UDP probes with an
/// `announce` packet, and broadcasts periodic beacons to `255.255.255.255:port`.
pub async fn run_udp_discovery_responder(
    bind_port: u16,
    daemon_id: Uuid,
    device_name: String,
) {
    let bind_addr = format!("0.0.0.0:{bind_port}");
    let socket = match UdpSocket::bind(&bind_addr).await {
        Ok(s) => s,
        Err(e) => {
            warn!(error = %e, bind = %bind_addr, "Failed to bind UDP discovery socket; UDP discovery disabled");
            return;
        }
    };

    if let Err(e) = socket.set_broadcast(true) {
        warn!(error = %e, "Failed to set SO_BROADCAST on UDP discovery socket");
    }

    let announce = DiscoveryAnnounce {
        msg_type: "announce".to_string(),
        protocol_version: PROTOCOL_VERSION.to_string(),
        daemon_id,
        device_name: device_name.clone(),
        port: bind_port,
    };

    let announce_bytes = match serde_json::to_vec(&announce) {
        Ok(b) => Arc::new(b),
        Err(e) => {
            error!(error = %e, "Failed to serialize UDP discovery announcement");
            return;
        }
    };

    let broadcast_target: SocketAddr = format!("255.255.255.255:{bind_port}").parse().unwrap();

    // Send initial announcement broadcast
    if let Err(e) = socket.send_to(&announce_bytes, broadcast_target).await {
        debug!(error = %e, "Initial UDP announcement broadcast skipped (network interface may still be initializing)");
    } else {
        info!(port = bind_port, "UDP discovery beacon active and broadcasted initial announcement");
    }

    let mut beacon_interval = tokio::time::interval(Duration::from_secs(UDP_BEACON_INTERVAL_SECS));
    // First tick fires immediately, consume it since we already sent an initial announcement
    beacon_interval.tick().await;

    let mut buf = [0u8; 1024];

    loop {
        tokio::select! {
            _ = beacon_interval.tick() => {
                // Periodic presence beacon for auto-detection by sleeping / newly awakened mobile devices
                if let Err(e) = socket.send_to(&announce_bytes, broadcast_target).await {
                    debug!(error = %e, "Periodic UDP beacon broadcast skipped");
                }
            }
            recv_res = socket.recv_from(&mut buf) => {
                match recv_res {
                    Ok((len, peer_addr)) => {
                        let data = &buf[..len];
                        if let Ok(probe) = serde_json::from_slice::<DiscoveryProbe>(data) {
                            if probe.msg_type == "discover" {
                                info!(peer = %peer_addr, "Received UDP discovery probe, sending announcement response");
                                if let Err(e) = socket.send_to(&announce_bytes, peer_addr).await {
                                    warn!(peer = %peer_addr, error = %e, "Failed to send UDP announcement to probe sender");
                                }
                            }
                        }
                    }
                    Err(e) => {
                        warn!(error = %e, "Error receiving on UDP discovery socket");
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_advertiser_lifecycle() {
        let id = Uuid::new_v4();
        let adv = DiscoveryAdvertiser::start("mconnect-test", 8765, &id);
        assert!(adv.is_ok());
        if let Ok(adv) = adv {
            adv.stop();
        }
    }

    #[test]
    fn test_udp_discovery_packet_serialization() {
        let id = Uuid::new_v4();
        let announce = DiscoveryAnnounce {
            msg_type: "announce".to_string(),
            protocol_version: PROTOCOL_VERSION.to_string(),
            daemon_id: id,
            device_name: "test-deck".to_string(),
            port: 8765,
        };

        let serialized = serde_json::to_string(&announce).expect("Serialize announce");
        assert!(serialized.contains("announce"));
        assert!(serialized.contains("test-deck"));

        let deserialized: DiscoveryAnnounce = serde_json::from_str(&serialized).expect("Deserialize announce");
        assert_eq!(deserialized, announce);

        let probe_json = r#"{"type":"discover","protocol_version":"1"}"#;
        let probe: DiscoveryProbe = serde_json::from_str(probe_json).expect("Deserialize probe");
        assert_eq!(probe.msg_type, "discover");
        assert_eq!(probe.protocol_version, "1");
    }

    #[tokio::test]
    async fn test_udp_responder_loopback_probe() {
        let daemon_id = Uuid::new_v4();
        let test_port = 8799;

        let responder_task = tokio::spawn(run_udp_discovery_responder(
            test_port,
            daemon_id,
            "unit-test-deck".to_string(),
        ));

        // Wait brief moment for socket to bind
        tokio::time::sleep(Duration::from_millis(50)).await;

        let client_socket = UdpSocket::bind("127.0.0.1:0").await.expect("Bind client socket");
        let probe = DiscoveryProbe {
            msg_type: "discover".to_string(),
            protocol_version: "1".to_string(),
        };
        let probe_bytes = serde_json::to_vec(&probe).unwrap();

        client_socket
            .send_to(&probe_bytes, format!("127.0.0.1:{test_port}"))
            .await
            .expect("Send probe");

        let mut recv_buf = [0u8; 1024];
        let recv_res = tokio::time::timeout(Duration::from_secs(1), client_socket.recv_from(&mut recv_buf)).await;

        responder_task.abort();

        assert!(recv_res.is_ok(), "Timed out waiting for UDP announcement response");
        let (len, _sender) = recv_res.unwrap().expect("Recv response");
        let announce: DiscoveryAnnounce = serde_json::from_slice(&recv_buf[..len]).expect("Parse response");
        assert_eq!(announce.msg_type, "announce");
        assert_eq!(announce.device_name, "unit-test-deck");
        assert_eq!(announce.daemon_id, daemon_id);
        assert_eq!(announce.port, test_port);
    }
}

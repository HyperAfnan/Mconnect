use mdns_sd::{DaemonEvent, Error as MdnsError, ServiceDaemon, ServiceInfo};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::net::{Ipv4Addr, SocketAddr};
use std::sync::Arc;
use std::time::{Duration, Instant};
use thiserror::Error;
use tokio::net::UdpSocket;
use tracing::{debug, error, info, warn};
use uuid::Uuid;

pub const SERVICE_TYPE: &str = "_deck._tcp.local.";
pub const PROTOCOL_VERSION: &str = "1";
pub const UDP_BEACON_INTERVAL_SECS: u64 = 30;
pub const MDNS_IP_CHECK_INTERVAL_SECS: u32 = 5;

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
    #[cfg(test)]
    service_info: ServiceInfo,
}

fn build_service_info(
    instance_name: &str,
    port: u16,
    daemon_id: &Uuid,
) -> Result<ServiceInfo, DiscoveryError> {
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
    )?
    .enable_addr_auto();

    Ok(service_info)
}

impl DiscoveryAdvertiser {
    pub fn start(
        instance_name: &str,
        port: u16,
        daemon_id: &Uuid,
    ) -> Result<Self, DiscoveryError> {
        let daemon = ServiceDaemon::new()?;
        if let Err(e) = daemon.set_ip_check_interval(MDNS_IP_CHECK_INTERVAL_SECS) {
            warn!(error = %e, "Failed to set mDNS IP check interval");
        }

        let service_info = build_service_info(instance_name, port, daemon_id)?;
        let fullname = service_info.get_fullname().to_string();

        info!(
            service_type = SERVICE_TYPE,
            instance = instance_name,
            port = port,
            fullname = %fullname,
            addr_auto = service_info.is_addr_auto(),
            ip_check_secs = MDNS_IP_CHECK_INTERVAL_SECS,
            "Broadcasting mDNS service advertisement"
        );

        daemon.register(service_info.clone())?;

        // Monitor host IP changes and re-announce so mDNS stays fresh after Wi-Fi reconnects
        if let Ok(events) = daemon.monitor() {
            let daemon_clone = daemon.clone();
            let base_info = service_info.clone();
            std::thread::Builder::new()
                .name("mconnect-mdns-monitor".to_string())
                .spawn(move || {
                    let mut last_reregister = Instant::now() - Duration::from_secs(10);
                    while let Ok(event) = events.recv() {
                        match event {
                            DaemonEvent::IpAdd(ip) => {
                                info!(%ip, "mDNS detected new host IP; refreshing service announcement");
                                if last_reregister.elapsed() >= Duration::from_secs(1) {
                                    last_reregister = Instant::now();
                                    if let Err(e) = daemon_clone.register(base_info.clone()) {
                                        warn!(error = %e, "Failed to refresh mDNS registration on IP add");
                                    }
                                }
                            }
                            DaemonEvent::IpDel(ip) => {
                                debug!(%ip, "mDNS detected removed host IP");
                            }
                            DaemonEvent::Error(e) => {
                                warn!(error = %e, "mDNS daemon error event");
                            }
                            _ => {}
                        }
                    }
                })
                .ok();
        }

        Ok(Self {
            daemon,
            fullname,
            #[cfg(test)]
            service_info,
        })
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

/// Computes directed IPv4 subnet broadcast targets from `/proc/net/route`
/// alongside the limited broadcast address `255.255.255.255`.
fn parse_proc_net_route_broadcasts(contents: &str) -> Vec<Ipv4Addr> {
    let mut seen = HashSet::new();
    let mut out = Vec::new();

    for line in contents.lines().skip(1) {
        let mut fields = line.split_whitespace();
        let Some(iface) = fields.next() else { continue };
        let Some(dest_hex) = fields.next() else { continue };
        let _gateway = fields.next();
        let _flags = fields.next();
        let _refcnt = fields.next();
        let _use = fields.next();
        let _metric = fields.next();
        let Some(mask_hex) = fields.next() else { continue };

        if iface == "lo"
            || iface.starts_with("docker")
            || iface.starts_with("br-")
            || iface.starts_with("virbr")
            || iface.starts_with("veth")
        {
            continue;
        }

        let (Ok(dest_raw), Ok(mask_raw)) = (
            u32::from_str_radix(dest_hex, 16),
            u32::from_str_radix(mask_hex, 16),
        ) else {
            continue;
        };

        let dest = u32::from_be_bytes(dest_raw.to_ne_bytes());
        let mask = u32::from_be_bytes(mask_raw.to_ne_bytes());
        if dest == 0 || mask == 0 || mask == u32::MAX {
            continue;
        }

        let broadcast = Ipv4Addr::from((dest & mask) | !mask);
        if seen.insert(broadcast) {
            out.push(broadcast);
        }
    }

    out
}

fn udp_broadcast_targets(bind_port: u16) -> Vec<SocketAddr> {
    let mut seen = HashSet::new();
    let mut targets = Vec::new();

    let limited = Ipv4Addr::BROADCAST;
    if seen.insert(limited) {
        targets.push(SocketAddr::from((limited, bind_port)));
    }

    if let Ok(contents) = std::fs::read_to_string("/proc/net/route") {
        for addr in parse_proc_net_route_broadcasts(&contents) {
            if seen.insert(addr) {
                targets.push(SocketAddr::from((addr, bind_port)));
            }
        }
    }

    targets
}

/// Resolves the UDP discovery bind socket address from `config.server.bind_address` and port.
pub fn resolve_udp_bind_addr(bind_address: &str, bind_port: u16) -> Result<SocketAddr, std::net::AddrParseError> {
    let ip: std::net::IpAddr = bind_address.parse()?;
    Ok(SocketAddr::from((ip, bind_port)))
}

/// Asynchronous UDP discovery responder and presence beacon.
///
/// Binds to `bind_address:bind_port`, answers incoming `discover` UDP probes with an
/// `announce` packet (filtered by `is_trusted_peer_ip` when `allow_only_private_network` is true),
/// and broadcasts periodic beacons when bound to an unspecified or non-loopback IPv4 address.
pub async fn run_udp_discovery_responder(
    bind_address: String,
    bind_port: u16,
    allow_only_private_network: bool,
    daemon_id: Uuid,
    device_name: String,
) {
    let bind_addr = match resolve_udp_bind_addr(&bind_address, bind_port) {
        Ok(addr) => addr,
        Err(e) => {
            warn!(error = %e, bind_address = %bind_address, "Invalid server.bind_address for UDP discovery; UDP discovery disabled");
            return;
        }
    };
    let socket = match UdpSocket::bind(bind_addr).await {
        Ok(s) => s,
        Err(e) => {
            warn!(error = %e, bind = %bind_addr, "Failed to bind UDP discovery socket; UDP discovery disabled");
            return;
        }
    };

    let should_broadcast = bind_addr.is_ipv4() && !bind_addr.ip().is_loopback();
    if should_broadcast {
        if let Err(e) = socket.set_broadcast(true) {
            warn!(error = %e, "Failed to set SO_BROADCAST on UDP discovery socket");
        }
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

    // Send initial announcement broadcast across all LAN broadcast targets when bound for LAN
    if should_broadcast {
        let mut initial_sent = false;
        for target in udp_broadcast_targets(bind_port) {
            match socket.send_to(&announce_bytes, target).await {
                Ok(_) => initial_sent = true,
                Err(e) => debug!(error = %e, %target, "Initial UDP announcement broadcast skipped"),
            }
        }
        if initial_sent {
            info!(bind = %bind_addr, "UDP discovery beacon active and broadcasted initial announcement");
        }
    } else {
        info!(bind = %bind_addr, "UDP discovery responder active (LAN broadcast disabled for bind address)");
    }

    let mut beacon_interval = tokio::time::interval(Duration::from_secs(UDP_BEACON_INTERVAL_SECS));
    // First tick fires immediately, consume it since we already sent an initial announcement
    beacon_interval.tick().await;

    let mut buf = [0u8; 1024];

    loop {
        tokio::select! {
            _ = beacon_interval.tick(), if should_broadcast => {
                // Periodic presence beacon for auto-detection by sleeping / newly awakened mobile devices
                for target in udp_broadcast_targets(bind_port) {
                    if let Err(e) = socket.send_to(&announce_bytes, target).await {
                        debug!(error = %e, %target, "Periodic UDP beacon broadcast skipped");
                    }
                }
            }
            recv_res = socket.recv_from(&mut buf) => {
                match recv_res {
                    Ok((len, peer_addr)) => {
                        if allow_only_private_network && !crate::server::is_trusted_peer_ip(&peer_addr.ip()) {
                            debug!(peer = %peer_addr, "Ignoring UDP discovery probe from non-private network");
                            continue;
                        }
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
            assert!(adv.service_info.is_addr_auto(), "mDNS ServiceInfo must enable addr_auto");
            adv.stop();
        }
    }

    #[test]
    fn test_parse_proc_net_route_broadcasts() {
        let sample = "\
Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\tMTU\tWindow\tIRTT
wlan0\t00000000\t011DA8C0\t0003\t0\t0\t600\t00000000\t0\t0\t0
docker0\t000011AC\t00000000\t0001\t0\t0\t0\t0000FFFF\t0\t0\t0
br-cbf577e7e37f\t000012AC\t00000000\t0001\t0\t0\t0\t0000FFFF\t0\t0\t0
wlan0\t001DA8C0\t00000000\t0001\t0\t0\t600\t00FFFFFF\t0\t0\t0
virbr0\t007AA8C0\t00000000\t0001\t0\t0\t0\t00FFFFFF\t0\t0\t0
";
        let addrs = parse_proc_net_route_broadcasts(sample);
        if cfg!(target_endian = "little") {
            assert_eq!(addrs, vec![Ipv4Addr::new(192, 168, 29, 255)]);
        } else {
            assert_eq!(addrs.len(), 1);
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
            "127.0.0.1".to_string(),
            test_port,
            true,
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

    #[test]
    fn test_resolve_udp_bind_addr() {
        let lo = resolve_udp_bind_addr("127.0.0.1", 8765).unwrap();
        assert_eq!(lo.to_string(), "127.0.0.1:8765");

        let v6 = resolve_udp_bind_addr("::1", 8765).unwrap();
        assert_eq!(v6.to_string(), "[::1]:8765");

        assert!(resolve_udp_bind_addr("not-an-ip", 8765).is_err());
    }
}

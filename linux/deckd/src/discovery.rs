use mdns_sd::{Error as MdnsError, ServiceDaemon, ServiceInfo};
use std::collections::HashMap;
use thiserror::Error;
use tracing::{info, warn};
use uuid::Uuid;

pub const SERVICE_TYPE: &str = "_deck._tcp.local.";
pub const PROTOCOL_VERSION: &str = "1";

#[derive(Debug, Error)]
pub enum DiscoveryError {
    #[error("mDNS internal error: {0}")]
    Mdns(#[from] MdnsError),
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
}

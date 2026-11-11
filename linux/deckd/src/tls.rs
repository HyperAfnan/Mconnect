use std::fs;
use std::path::Path;
use std::sync::Arc;
use tokio_rustls::rustls;
use rustls_pki_types::{CertificateDer, PrivateKeyDer};
use sha2::{Digest, Sha256};
use tracing::info;

pub const CERT_FILE_NAME: &str = "cert.pem";
pub const KEY_FILE_NAME: &str = "key.pem";

pub struct TlsIdentity {
    pub server_config: Arc<rustls::ServerConfig>,
    pub cert_fingerprint_sha256: String,
}

fn enforce_0600(path: &Path) {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(path, fs::Permissions::from_mode(0o600));
    }
}

/// Compute uppercase colon-delimited SHA-256 fingerprint from DER certificate bytes
pub fn compute_sha256_fingerprint(cert_der: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(cert_der);
    let result = hasher.finalize();
    result
        .iter()
        .map(|b| format!("{:02X}", b))
        .collect::<Vec<String>>()
        .join(":")
}

/// Load existing PEM certificate and private key, or generate a fresh self-signed
/// X.509 certificate and private key with mode 0600.
pub fn load_or_generate_tls_identity(
    config_dir: &Path,
    hostname: &str,
) -> Result<TlsIdentity, Box<dyn std::error::Error + Send + Sync>> {
    let cert_path = config_dir.join(CERT_FILE_NAME);
    let key_path = config_dir.join(KEY_FILE_NAME);

    if cert_path.exists() && key_path.exists() {
        enforce_0600(&cert_path);
        enforce_0600(&key_path);

        let cert_pem = fs::read_to_string(&cert_path)?;
        let key_pem = fs::read_to_string(&key_path)?;

        let certs = rustls_pemfile::certs(&mut cert_pem.as_bytes())
            .collect::<Result<Vec<CertificateDer<'static>>, _>>()?;
        let key = rustls_pemfile::private_key(&mut key_pem.as_bytes())?
            .ok_or_else(|| "No private key found in key.pem")?;

        if let Some(first_cert) = certs.first() {
            let fingerprint = compute_sha256_fingerprint(first_cert.as_ref());
            let server_config = build_server_config(certs, key)?;
            info!(fingerprint = %fingerprint, "Loaded existing TLS certificate");
            return Ok(TlsIdentity {
                server_config,
                cert_fingerprint_sha256: fingerprint,
            });
        }
    }

    info!("Generating new self-signed X.509 certificate for daemon TLS...");
    let san_localhost = "localhost".to_string();
    let san_hostname = format!("{}.local", hostname);
    let san_mconnect = "mconnect.local".to_string();
    let san_ip4 = "127.0.0.1".to_string();
    let san_ip6 = "::1".to_string();

    let sans = vec![san_localhost, san_hostname, san_mconnect, san_ip4, san_ip6];
    let key_pair = rcgen::KeyPair::generate_for(&rcgen::PKCS_ED25519)?;
    let key_pem = key_pair.serialize_pem();

    let params = rcgen::CertificateParams::new(sans)?;
    let cert = params.self_signed(&key_pair)?;

    let cert_pem = cert.pem();
    let cert_der = cert.der().to_vec();

    crate::pairing::write_secure_file(&cert_path, &cert_pem)?;
    crate::pairing::write_secure_file(&key_path, &key_pem)?;

    let fingerprint = compute_sha256_fingerprint(&cert_der);
    let certs = vec![CertificateDer::from(cert_der)];
    let key = rustls_pemfile::private_key(&mut key_pem.as_bytes())?
        .ok_or_else(|| "Failed to parse generated private key")?;

    let server_config = build_server_config(certs, key)?;
    info!(fingerprint = %fingerprint, "Generated and saved new self-signed TLS certificate (0600)");

    Ok(TlsIdentity {
        server_config,
        cert_fingerprint_sha256: fingerprint,
    })
}

fn build_server_config(
    certs: Vec<CertificateDer<'static>>,
    key: PrivateKeyDer<'static>,
) -> Result<Arc<rustls::ServerConfig>, Box<dyn std::error::Error + Send + Sync>> {
    let mut config = rustls::ServerConfig::builder_with_provider(Arc::new(
        rustls::crypto::ring::default_provider(),
    ))
    .with_safe_default_protocol_versions()?
    .with_no_client_auth()
    .with_single_cert(certs, key)?;

    config.alpn_protocols = vec![b"mconnect/1.0".to_vec(), b"http/1.1".to_vec()];
    Ok(Arc::new(config))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_compute_sha256_fingerprint_deterministic() {
        let fake_der = b"mconnect-sample-certificate-der-bytes";
        let fp1 = compute_sha256_fingerprint(fake_der);
        let fp2 = compute_sha256_fingerprint(fake_der);
        assert_eq!(fp1, fp2);
        assert_eq!(fp1.split(':').count(), 32);
    }

    #[test]
    fn test_load_or_generate_tls_identity_lifecycle() {
        let temp_dir = std::env::temp_dir().join(format!("deckd-tls-test-{}", uuid::Uuid::new_v4()));
        let _ = fs::create_dir_all(&temp_dir);

        let identity1 = load_or_generate_tls_identity(&temp_dir, "test-host").expect("generate tls identity");
        assert!(!identity1.cert_fingerprint_sha256.is_empty());
        assert_eq!(identity1.cert_fingerprint_sha256.split(':').count(), 32);

        // Check files exist and mode is 0600 on Unix
        let cert_path = temp_dir.join(CERT_FILE_NAME);
        let key_path = temp_dir.join(KEY_FILE_NAME);
        assert!(cert_path.exists());
        assert!(key_path.exists());

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let cert_mode = fs::metadata(&cert_path).unwrap().permissions().mode() & 0o777;
            let key_mode = fs::metadata(&key_path).unwrap().permissions().mode() & 0o777;
            assert_eq!(cert_mode, 0o600);
            assert_eq!(key_mode, 0o600);
        }

        // Second load must reload existing identity with same fingerprint
        let identity2 = load_or_generate_tls_identity(&temp_dir, "test-host").expect("load existing tls identity");
        assert_eq!(identity1.cert_fingerprint_sha256, identity2.cert_fingerprint_sha256);

        let _ = fs::remove_file(&cert_path);
        let _ = fs::remove_file(&key_path);
        let _ = fs::remove_dir(&temp_dir);
    }
}

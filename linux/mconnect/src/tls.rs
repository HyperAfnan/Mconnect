use std::fs;
use std::path::Path;
use std::sync::Arc;
use tokio_rustls::rustls;
use rustls::client::danger::HandshakeSignatureValid;
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::{DigitallySignedStruct, DistinguishedName, SignatureScheme};
use rustls_pki_types::{CertificateDer, PrivateKeyDer, UnixTime};
use sha2::{Digest, Sha256};
use tracing::{info, warn};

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

/// Converts Unix days since 1970-01-01 to proleptic Gregorian (year, month, day).
/// Uses Howard Hinnant's civil-from-days algorithm to avoid extra date-time dependencies.
fn days_to_ymd(days: i64) -> (i32, u8, u8) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64; // [0, 146096]
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365; // [0, 399]
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100); // [0, 365]
    let mp = (5 * doy + 2) / 153; // [0, 11]
    let d = doy - (153 * mp + 2) / 5 + 1; // [1, 31]
    let m = if mp < 10 { mp + 3 } else { mp - 9 }; // [1, 12]
    let year = if m <= 2 { y + 1 } else { y };
    (year as i32, m as u8, d as u8)
}

/// Returns `(start_y, start_m, start_d, end_y, end_m, end_d)` covering yesterday through +10 years.
fn cert_validity_window() -> (i32, u8, u8, i32, u8, u8) {
    let now_secs = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64;
    let today_days = now_secs / 86_400;
    let (sy, sm, sd) = days_to_ymd(today_days - 1);
    let (ey, em, ed) = days_to_ymd(today_days + 3650);
    (sy, sm, sd, ey, em, ed)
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

/// Returns true if the X.509 certificate DER bytes contain the Ed25519 algorithm OID (1.3.101.112).
pub fn is_ed25519_cert(cert_der: &[u8]) -> bool {
    const ED25519_OID_DER: [u8; 5] = [0x06, 0x03, 0x2b, 0x65, 0x70];
    cert_der.windows(ED25519_OID_DER.len()).any(|w| w == ED25519_OID_DER)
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
        let key = rustls_pemfile::private_key(&mut key_pem.as_bytes())?;

        if let (Some(first_cert), Some(key)) = (certs.first(), key) {
            if is_ed25519_cert(first_cert.as_ref()) {
                warn!(
                    cert_file = %cert_path.display(),
                    "Existing TLS certificate uses Ed25519 (incompatible with Android BoringSSL/Conscrypt TLS); auto-migrating to ECDSA P-256..."
                );
                let _ = fs::remove_file(&cert_path);
                let _ = fs::remove_file(&key_path);
            } else {
                let fingerprint = compute_sha256_fingerprint(first_cert.as_ref());
                match build_server_config(certs, key) {
                    Ok(server_config) => {
                        info!(fingerprint = %fingerprint, "Loaded existing TLS certificate");
                        return Ok(TlsIdentity {
                            server_config,
                            cert_fingerprint_sha256: fingerprint,
                        });
                    }
                    Err(e) => {
                        warn!(
                            error = %e,
                            "Failed to construct TLS server config from existing certs; regenerating fresh ECDSA P-256 credentials..."
                        );
                        let _ = fs::remove_file(&cert_path);
                        let _ = fs::remove_file(&key_path);
                    }
                }
            }
        }
    }

    info!("Generating new self-signed X.509 certificate (ECDSA P-256) for daemon TLS...");
    let san_localhost = "localhost".to_string();
    let san_hostname = format!("{}.local", hostname);
    let san_mconnect = "mconnect.local".to_string();
    let san_ip4 = "127.0.0.1".to_string();
    let san_ip6 = "::1".to_string();

    let sans = vec![san_localhost, san_hostname, san_mconnect, san_ip4, san_ip6];
    let key_pair = rcgen::KeyPair::generate_for(&rcgen::PKCS_ECDSA_P256_SHA256)?;
    let key_pem = key_pair.serialize_pem();

    let mut params = rcgen::CertificateParams::new(sans)?;
    let mut dn = rcgen::DistinguishedName::new();
    dn.push(rcgen::DnType::CommonName, format!("mconnect-{hostname}"));
    params.distinguished_name = dn;
    let (start_y, start_m, start_d, end_y, end_m, end_d) = cert_validity_window();
    params.not_before = rcgen::date_time_ymd(start_y, start_m, start_d);
    params.not_after = rcgen::date_time_ymd(end_y, end_m, end_d);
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
    info!(fingerprint = %fingerprint, "Generated and saved new self-signed TLS certificate (ECDSA P-256, mode 0600)");

    Ok(TlsIdentity {
        server_config,
        cert_fingerprint_sha256: fingerprint,
    })
}

/// Extracts the SHA-256 fingerprint of the peer's leaf client certificate from an active mTLS session.
pub fn extract_peer_cert_fingerprint(conn: &rustls::ServerConnection) -> Option<String> {
    conn.peer_certificates()
        .and_then(|certs| certs.first())
        .map(|der| compute_sha256_fingerprint(der.as_ref()))
}

/// Custom mandatory client-certificate verifier for mutual TLS (KDE Connect model).
///
/// Requires every connecting client to present a certificate and cryptographically prove
/// possession of the matching private key during the TLS handshake. Authorization against
/// the pinned `client_cert_fingerprint_sha256` happens immediately afterward in `server/auth.rs`
/// using constant-time comparison against `trusted_devices.toml`.
#[derive(Debug)]
struct PinningClientCertVerifier {
    provider: Arc<rustls::crypto::CryptoProvider>,
}

impl PinningClientCertVerifier {
    fn new(provider: Arc<rustls::crypto::CryptoProvider>) -> Self {
        Self { provider }
    }
}

impl ClientCertVerifier for PinningClientCertVerifier {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }

    fn offer_client_auth(&self) -> bool {
        true
    }

    fn client_auth_mandatory(&self) -> bool {
        true
    }

    fn verify_client_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _now: UnixTime,
    ) -> Result<ClientCertVerified, rustls::Error> {
        if end_entity.as_ref().is_empty() {
            return Err(rustls::Error::InvalidCertificate(
                rustls::CertificateError::BadEncoding,
            ));
        }
        // Proof-of-possession signature verification runs in verify_tls{12,13}_signature,
        // and trust pinning against trusted_devices.toml runs in server/auth.rs.
        Ok(ClientCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

fn build_server_config(
    certs: Vec<CertificateDer<'static>>,
    key: PrivateKeyDer<'static>,
) -> Result<Arc<rustls::ServerConfig>, Box<dyn std::error::Error + Send + Sync>> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let client_verifier = Arc::new(PinningClientCertVerifier::new(Arc::clone(&provider)));
    let mut config = rustls::ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()?
        .with_client_cert_verifier(client_verifier)
        .with_single_cert(certs, key)?;

    config.alpn_protocols = vec![b"mconnect/2.0".to_vec(), b"mconnect/1.0".to_vec(), b"http/1.1".to_vec()];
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
        let temp_dir = std::env::temp_dir().join(format!("mconnect-tls-test-{}", uuid::Uuid::new_v4()));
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

    #[test]
    fn test_is_ed25519_cert_detection() {
        let ed_key = rcgen::KeyPair::generate_for(&rcgen::PKCS_ED25519).expect("gen ed25519");
        let ed_params = rcgen::CertificateParams::new(vec!["localhost".to_string()]).expect("params");
        let ed_cert = ed_params.self_signed(&ed_key).expect("cert");
        assert!(is_ed25519_cert(ed_cert.der()));

        let ecdsa_key = rcgen::KeyPair::generate_for(&rcgen::PKCS_ECDSA_P256_SHA256).expect("gen ecdsa");
        let ecdsa_params = rcgen::CertificateParams::new(vec!["localhost".to_string()]).expect("params");
        let ecdsa_cert = ecdsa_params.self_signed(&ecdsa_key).expect("cert");
        assert!(!is_ed25519_cert(ecdsa_cert.der()));
    }

    #[test]
    fn test_auto_migration_from_ed25519() {
        let temp_dir = std::env::temp_dir().join(format!("mconnect-migration-test-{}", uuid::Uuid::new_v4()));
        let _ = fs::create_dir_all(&temp_dir);

        // Intentionally create legacy Ed25519 cert and key
        let ed_key = rcgen::KeyPair::generate_for(&rcgen::PKCS_ED25519).expect("gen ed25519");
        let ed_params = rcgen::CertificateParams::new(vec!["localhost".to_string()]).expect("params");
        let ed_cert = ed_params.self_signed(&ed_key).expect("cert");

        let cert_path = temp_dir.join(CERT_FILE_NAME);
        let key_path = temp_dir.join(KEY_FILE_NAME);
        crate::pairing::write_secure_file(&cert_path, &ed_cert.pem()).expect("write cert");
        crate::pairing::write_secure_file(&key_path, &ed_key.serialize_pem()).expect("write key");

        // Verify it was detected as ed25519
        assert!(is_ed25519_cert(ed_cert.der()));

        // Call load_or_generate_tls_identity; should detect Ed25519 and auto-migrate to ECDSA P-256
        let identity = load_or_generate_tls_identity(&temp_dir, "migrated-host").expect("auto migration");
        assert!(!identity.cert_fingerprint_sha256.is_empty());

        // Check new cert on disk is ECDSA P-256 (not Ed25519)
        let new_cert_pem = fs::read_to_string(&cert_path).expect("read new cert");
        let new_certs = rustls_pemfile::certs(&mut new_cert_pem.as_bytes())
            .collect::<Result<Vec<CertificateDer<'static>>, _>>()
            .expect("parse cert");
        assert!(!is_ed25519_cert(new_certs[0].as_ref()));

        let _ = fs::remove_file(&cert_path);
        let _ = fs::remove_file(&key_path);
        let _ = fs::remove_dir(&temp_dir);
    }

    #[test]
    fn test_generated_cert_cn_and_validity() {
        assert_eq!(days_to_ymd(0), (1970, 1, 1));
        assert_eq!(days_to_ymd(20_454), (2026, 1, 1));

        let (sy, _sm, _sd, ey, _em, _ed) = cert_validity_window();
        assert!(sy >= 2025 && ey - sy >= 9 && ey - sy <= 11);

        let temp_dir = std::env::temp_dir().join(format!("mconnect-cn-test-{}", uuid::Uuid::new_v4()));
        let _ = fs::create_dir_all(&temp_dir);
        let _ident = load_or_generate_tls_identity(&temp_dir, "my-arch-box").expect("gen cert");
        let cert_pem = fs::read_to_string(temp_dir.join(CERT_FILE_NAME)).unwrap();
        let certs = rustls_pemfile::certs(&mut cert_pem.as_bytes())
            .collect::<Result<Vec<CertificateDer<'static>>, _>>()
            .unwrap();
        let der = certs[0].as_ref();
        assert!(der.windows(b"mconnect-my-arch-box".len()).any(|w| w == b"mconnect-my-arch-box"));
        assert!(!der.windows(b"rcgen self signed cert".len()).any(|w| w == b"rcgen self signed cert"));
        let _ = fs::remove_dir_all(&temp_dir);
    }

    #[derive(Debug)]
    struct AcceptAnyServerCertVerifier(Arc<rustls::crypto::CryptoProvider>);

    impl rustls::client::danger::ServerCertVerifier for AcceptAnyServerCertVerifier {
        fn verify_server_cert(
            &self,
            _end_entity: &CertificateDer<'_>,
            _intermediates: &[CertificateDer<'_>],
            _server_name: &rustls_pki_types::ServerName<'_>,
            _ocsp_response: &[u8],
            _now: UnixTime,
        ) -> Result<rustls::client::danger::ServerCertVerified, rustls::Error> {
            Ok(rustls::client::danger::ServerCertVerified::assertion())
        }

        fn verify_tls12_signature(
            &self,
            message: &[u8],
            cert: &CertificateDer<'_>,
            dss: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, rustls::Error> {
            rustls::crypto::verify_tls12_signature(
                message,
                cert,
                dss,
                &self.0.signature_verification_algorithms,
            )
        }

        fn verify_tls13_signature(
            &self,
            message: &[u8],
            cert: &CertificateDer<'_>,
            dss: &DigitallySignedStruct,
        ) -> Result<HandshakeSignatureValid, rustls::Error> {
            rustls::crypto::verify_tls13_signature(
                message,
                cert,
                dss,
                &self.0.signature_verification_algorithms,
            )
        }

        fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
            self.0.signature_verification_algorithms.supported_schemes()
        }
    }

    #[tokio::test]
    async fn test_mtls_requires_client_cert_and_extracts_fingerprint() {
        let temp_dir = std::env::temp_dir().join(format!("mconnect-mtls-test-{}", uuid::Uuid::new_v4()));
        let _ = fs::create_dir_all(&temp_dir);
        let ident = load_or_generate_tls_identity(&temp_dir, "mtls-host").expect("gen server tls");
        let acceptor = tokio_rustls::TlsAcceptor::from(ident.server_config);

        // Build a self-signed ECDSA P-256 client cert
        let client_key = rcgen::KeyPair::generate_for(&rcgen::PKCS_ECDSA_P256_SHA256).unwrap();
        let mut client_params = rcgen::CertificateParams::new(vec![]).unwrap();
        client_params.distinguished_name.push(rcgen::DnType::CommonName, "phone-test-id");
        let client_cert = client_params.self_signed(&client_key).unwrap();
        let expected_fp = compute_sha256_fingerprint(client_cert.der());
        let client_key_der = rustls_pemfile::private_key(&mut client_key.serialize_pem().as_bytes())
            .unwrap()
            .unwrap();

        let provider = Arc::new(rustls::crypto::ring::default_provider());
        let client_cfg_with_cert = rustls::ClientConfig::builder_with_provider(Arc::clone(&provider))
            .with_safe_default_protocol_versions()
            .unwrap()
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(AcceptAnyServerCertVerifier(Arc::clone(&provider))))
            .with_client_auth_cert(vec![CertificateDer::from(client_cert.der().to_vec())], client_key_der)
            .unwrap();

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let acc1 = acceptor.clone();
        let server1 = tokio::spawn(async move {
            let (sock, _) = listener.accept().await.unwrap();
            let tls = acc1.accept(sock).await.expect("mTLS handshake must succeed with client cert");
            extract_peer_cert_fingerprint(tls.get_ref().1)
        });

        let connector1 = tokio_rustls::TlsConnector::from(Arc::new(client_cfg_with_cert));
        let tcp1 = tokio::net::TcpStream::connect(addr).await.unwrap();
        let server_name = rustls_pki_types::ServerName::try_from("localhost").unwrap();
        let _cli1 = connector1.connect(server_name.clone(), tcp1).await.expect("client mTLS ok");
        let extracted_fp = server1.await.unwrap();
        assert_eq!(extracted_fp.as_deref(), Some(expected_fp.as_str()));

        // Client with NO certificate must be rejected by mandatory mTLS verifier
        let client_cfg_no_cert = rustls::ClientConfig::builder_with_provider(Arc::clone(&provider))
            .with_safe_default_protocol_versions()
            .unwrap()
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(AcceptAnyServerCertVerifier(provider)))
            .with_no_client_auth();
        let listener2 = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr2 = listener2.local_addr().unwrap();
        let server2 = tokio::spawn(async move {
            let (sock, _) = listener2.accept().await.unwrap();
            acceptor.accept(sock).await
        });
        let connector2 = tokio_rustls::TlsConnector::from(Arc::new(client_cfg_no_cert));
        let tcp2 = tokio::net::TcpStream::connect(addr2).await.unwrap();
        let _ = connector2.connect(server_name, tcp2).await;
        assert!(server2.await.unwrap().is_err(), "server must reject TLS client without certificate");

        let _ = fs::remove_dir_all(&temp_dir);
    }
}

package dev.desx.connection

import android.util.Log
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class TlsPinningTrustManager(
    private val pinnedFingerprintProvider: () -> String?
) : X509TrustManager {

    companion object {
        private const val TAG = "TlsPinning"

        fun normalizeFingerprint(raw: String): String {
            return raw.replace(":", "").trim().uppercase()
        }

        fun computeFingerprint(cert: X509Certificate): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            return digest.joinToString(":") { "%02X".format(it) }
        }

        fun createSslContext(
            trustManager: X509TrustManager,
            keyManager: KeyManager? = null
        ): SSLContext {
            val sslContext = SSLContext.getInstance("TLS")
            val keyManagers = keyManager?.let { arrayOf(it) }
            sslContext.init(keyManagers, arrayOf(trustManager), SecureRandom())
            return sslContext
        }

        val AllowAllHostnameVerifier = HostnameVerifier { _, _ ->
            // Hostname verification is bypassed in favor of strict SHA-256 certificate fingerprint pinning,
            // which cryptographically guarantees authenticity for dynamic local LAN IPs / mDNS names.
            true
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        // Client certs not required for one-way daemon TLS
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        if (chain.isNullOrEmpty()) {
            throw CertificateException("Server certificate chain is empty")
        }

        val serverCert = chain[0]
        val actualFingerprint = computeFingerprint(serverCert)
        val expected = pinnedFingerprintProvider()

        if (expected.isNullOrBlank()) {
            Log.w(TAG, "No pinned certificate fingerprint configured; rejecting unverified connection")
            throw CertificateException("Server certificate rejected: No pinned SHA-256 fingerprint provided")
        }

        val normActual = normalizeFingerprint(actualFingerprint).toByteArray(Charsets.UTF_8)
        val normExpected = normalizeFingerprint(expected).toByteArray(Charsets.UTF_8)

        if (!MessageDigest.isEqual(normActual, normExpected)) {
            Log.e(TAG, "Certificate fingerprint mismatch! Expected: $expected, Actual: $actualFingerprint")
            throw CertificateException(
                "Certificate fingerprint mismatch: Server provided cert with fingerprint $actualFingerprint, expected $expected"
            )
        }

        Log.d(TAG, "Certificate validated successfully against pinned fingerprint: $expected")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> {
        return arrayOf()
    }
}

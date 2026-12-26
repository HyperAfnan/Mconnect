package dev.desx.connection

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.math.BigInteger
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Calendar
import java.util.Date
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal

/**
 * Manages the device-bound ECDSA P-256 mTLS client identity inside Android Keystore.
 *
 * The private key never leaves the hardware/TEE-backed Keystore. Key generation is
 * performed lazily on the first TLS handshake (off startup/main thread) using the
 * persisted [deviceIdProvider] as the certificate Common Name (`CN=<device_id>`).
 */
class ClientKeyManager(
    private val deviceIdProvider: () -> String,
    private val alias: String = DEFAULT_ALIAS
) {
    private val lock = Any()

    @Volatile
    private var cachedCert: X509Certificate? = null

    @Volatile
    private var cachedPrivateKey: PrivateKey? = null

    private fun ensureKeyEntryLocked(): Pair<PrivateKey, X509Certificate> {
        val existingKey = cachedPrivateKey
        val existingCert = cachedCert
        if (existingKey != null && existingCert != null) {
            return existingKey to existingCert
        }

        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(LEGACY_ALIAS)) {
            runCatching { keyStore.deleteEntry(LEGACY_ALIAS) }
                .onSuccess { Log.i(TAG, "Removed legacy Keystore alias '$LEGACY_ALIAS' lacking DIGEST_NONE") }
        }
        if (keyStore.containsAlias(alias)) {
            val key = keyStore.getKey(alias, null) as? PrivateKey
            val cert = keyStore.getCertificate(alias) as? X509Certificate
            if (key != null && cert != null) {
                cachedPrivateKey = key
                cachedCert = cert
                return key to cert
            }
            Log.w(TAG, "Existing Keystore entry '$alias' incomplete; regenerating client certificate")
            keyStore.deleteEntry(alias)
        }

        val sanitizedCn = sanitizeCommonName(deviceIdProvider())
        val notBefore = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }.time
        val notAfter = Calendar.getInstance().apply { add(Calendar.YEAR, 10) }.time
        val serial = BigInteger(63, SecureRandom()).let {
            if (it.signum() <= 0) BigInteger.ONE else it
        }

        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            // Conscrypt/BoringSSL hashes the TLS 1.2/1.3 handshake transcript in native code
            // and calls NONEwithECDSA on the Keystore private key, so DIGEST_NONE is required.
            .setDigests(
                KeyProperties.DIGEST_NONE,
                KeyProperties.DIGEST_SHA256,
                KeyProperties.DIGEST_SHA384,
                KeyProperties.DIGEST_SHA512
            )
            .setCertificateSubject(X500Principal("CN=$sanitizedCn"))
            .setCertificateSerialNumber(serial)
            .setCertificateNotBefore(notBefore)
            .setCertificateNotAfter(notAfter)
            .setUserAuthenticationRequired(false)
            .build()

        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        generator.initialize(spec)
        generator.generateKeyPair()

        val key = keyStore.getKey(alias, null) as? PrivateKey
            ?: throw IllegalStateException("Generated Keystore private key missing for alias '$alias'")
        val cert = keyStore.getCertificate(alias) as? X509Certificate
            ?: throw IllegalStateException("Generated Keystore certificate missing for alias '$alias'")

        cachedPrivateKey = key
        cachedCert = cert
        Log.i(TAG, "Generated ECDSA P-256 mTLS client cert (CN=$sanitizedCn, fp=${TlsPinningTrustManager.computeFingerprint(cert)})")
        return key to cert
    }

    private fun ensureKeyEntry(): Pair<PrivateKey, X509Certificate> {
        val k = cachedPrivateKey
        val c = cachedCert
        if (k != null && c != null) return k to c
        return synchronized(lock) { ensureKeyEntryLocked() }
    }

    fun getClientCertFingerprintSha256(): String {
        val (_, cert) = ensureKeyEntry()
        return TlsPinningTrustManager.computeFingerprint(cert)
    }

    fun createKeyManager(): X509ExtendedKeyManager {
        return object : X509ExtendedKeyManager() {
            private fun matchesEc(keyType: String?): Boolean {
                return keyType != null && keyType.startsWith("EC", ignoreCase = true)
            }

            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? {
                return if (keyType == null || matchesEc(keyType)) arrayOf(alias) else null
            }

            override fun chooseClientAlias(
                keyTypes: Array<out String>?,
                issuers: Array<out Principal>?,
                socket: Socket?
            ): String? {
                if (keyTypes != null && keyTypes.none { matchesEc(it) }) {
                    return null
                }
                return try {
                    ensureKeyEntry()
                    alias
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to load/generate Android Keystore mTLS client certificate", e)
                    null
                }
            }

            override fun chooseEngineClientAlias(
                keyTypes: Array<out String>?,
                issuers: Array<out Principal>?,
                engine: SSLEngine?
            ): String? {
                return chooseClientAlias(keyTypes, issuers, null)
            }

            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

            override fun chooseServerAlias(
                keyType: String?,
                issuers: Array<out Principal>?,
                socket: Socket?
            ): String? = null

            override fun getCertificateChain(requestedAlias: String?): Array<X509Certificate>? {
                if (requestedAlias != alias) return null
                return try {
                    val (_, cert) = ensureKeyEntry()
                    arrayOf(cert)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to read client certificate chain for '$requestedAlias'", e)
                    null
                }
            }

            override fun getPrivateKey(requestedAlias: String?): PrivateKey? {
                if (requestedAlias != alias) return null
                return try {
                    val (key, _) = ensureKeyEntry()
                    key
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to read client private key for '$requestedAlias'", e)
                    null
                }
            }
        }
    }

    companion object {
        private const val TAG = "ClientKeyManager"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val LEGACY_ALIAS = "desx_mtls_client_v1"
        const val DEFAULT_ALIAS = "desx_mtls_client_v2"

        internal fun sanitizeCommonName(raw: String): String {
            val cleaned = raw.replace(Regex("[^a-zA-Z0-9._-]"), "").take(64)
            return cleaned.ifBlank { "mconnect-android" }
        }
    }
}

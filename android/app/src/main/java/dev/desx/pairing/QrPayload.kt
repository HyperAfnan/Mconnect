package dev.desx.pairing

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class QrPayload(
    val endpoint: String,
    @SerialName("daemon_id")
    val daemonId: String,
    @SerialName("device_name")
    val deviceName: String,
    @SerialName("pairing_token")
    val pairingToken: String,
    @SerialName("expires_at")
    val expiresAt: Long,
    @SerialName("cert_fingerprint_sha256")
    val certFingerprintSha256: String? = null
) {
    val isExpired: Boolean
        get() = (System.currentTimeMillis() / 1000) > expiresAt

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(rawJson: String): Result<QrPayload> {
            return runCatching {
                json.decodeFromString<QrPayload>(rawJson)
            }
        }
    }
}

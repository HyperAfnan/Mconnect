package dev.desx.pairing

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.google.crypto.tink.Aead
import dev.desx.model.DiscoveredDeck
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException

@Serializable
data class PairingStoreState(
    val clientDeviceId: String = "",
    val pairedDecks: List<PairedDeck> = emptyList()
)

data class SanitizedPairingResult(
    val state: PairingStoreState,
    val purgedMissingCertCount: Int = 0,
    val clearedInvalidEndpointCount: Int = 0
)

fun sanitizePairingState(state: PairingStoreState): SanitizedPairingResult {
    val withCert = state.pairedDecks.filter { !it.certFingerprintSha256.isNullOrBlank() }
    val purged = state.pairedDecks.size - withCert.size
    var clearedEndpoints = 0
    val valid = withCert.map { deck ->
        if (deck.lastKnownEndpoint.isNotBlank() && !DiscoveredDeck.isValidEndpoint(deck.lastKnownEndpoint)) {
            clearedEndpoints++
            deck.copy(lastKnownEndpoint = "")
        } else {
            deck
        }
    }
    return SanitizedPairingResult(
        state = state.copy(pairedDecks = valid),
        purgedMissingCertCount = purged,
        clearedInvalidEndpointCount = clearedEndpoints
    )
}

class EncryptedPairingSerializer(
    private val aeadProvider: () -> Aead,
    private val aad: ByteArray = DEFAULT_AAD
) : Serializer<PairingStoreState> {

    private val json = Json { ignoreUnknownKeys = true }

    override val defaultValue: PairingStoreState = PairingStoreState()

    override suspend fun readFrom(input: InputStream): PairingStoreState {
        val ciphertext = input.readBytes()
        if (ciphertext.isEmpty()) {
            return defaultValue
        }
        return try {
            val plaintext = aeadProvider().decrypt(ciphertext, aad)
            json.decodeFromString<PairingStoreState>(plaintext.toString(Charsets.UTF_8))
        } catch (e: GeneralSecurityException) {
            throw CorruptionException("Failed to decrypt pairing store", e)
        } catch (e: SerializationException) {
            throw CorruptionException("Failed to parse pairing store JSON", e)
        } catch (e: IllegalArgumentException) {
            throw CorruptionException("Malformed pairing store payload", e)
        } catch (e: SecurityException) {
            throw CorruptionException("Keystore unavailable while reading pairing store", e)
        }
    }

    override suspend fun writeTo(t: PairingStoreState, output: OutputStream) {
        val plaintext = json.encodeToString(t).toByteArray(Charsets.UTF_8)
        val ciphertext = aeadProvider().encrypt(plaintext, aad)
        output.write(ciphertext)
    }

    companion object {
        val DEFAULT_AAD: ByteArray = "desx_pairing_v1".toByteArray(Charsets.UTF_8)
    }
}

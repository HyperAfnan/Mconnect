package dev.desx.pairing

import androidx.datastore.core.CorruptionException
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.aead.AeadConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class PairingStoreTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun registerTink() {
            AeadConfig.register()
        }

        private fun createInMemoryAead(): Aead {
            val handle = KeysetHandle.generateNew(KeyTemplates.get("AES256_GCM"))
            return handle.getPrimitive(Aead::class.java)
        }
    }

    @Test
    fun roundTripEncryptsAndDecryptsState() = runBlocking {
        val aead = createInMemoryAead()
        val serializer = EncryptedPairingSerializer(aeadProvider = { aead })
        val original = PairingStoreState(
            clientDeviceId = "phone-uuid-123",
            pairedDecks = listOf(
                PairedDeck(
                    daemonId = "daemon-abc",
                    deviceName = "archlinux",
                    lastKnownEndpoint = "wss://192.168.1.10:8443/ws",
                    authToken = "legacy-token-placeholder",
                    pairedAtMs = 1_700_000_000_000L,
                    certFingerprintSha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
                )
            )
        )

        val out = ByteArrayOutputStream()
        serializer.writeTo(original, out)
        val ciphertext = out.toByteArray()

        // Ensure ciphertext does not leak plaintext fields
        val asText = ciphertext.toString(Charsets.UTF_8)
        assertFalse(asText.contains("archlinux"))
        assertFalse(asText.contains("phone-uuid-123"))

        val decoded = serializer.readFrom(ByteArrayInputStream(ciphertext))
        assertEquals(original, decoded)
    }

    @Test
    fun emptyStreamReturnsDefaultValue() = runBlocking {
        val aead = createInMemoryAead()
        val serializer = EncryptedPairingSerializer(aeadProvider = { aead })
        val decoded = serializer.readFrom(ByteArrayInputStream(ByteArray(0)))
        assertEquals(PairingStoreState(), decoded)
    }

    @Test
    fun tamperedCiphertextThrowsCorruptionException() = runBlocking {
        val aead = createInMemoryAead()
        val serializer = EncryptedPairingSerializer(aeadProvider = { aead })
        val out = ByteArrayOutputStream()
        serializer.writeTo(PairingStoreState(clientDeviceId = "dev-1"), out)
        val ciphertext = out.toByteArray()
        ciphertext[ciphertext.lastIndex] = (ciphertext.last().toInt() xor 0xFF).toByte()

        try {
            serializer.readFrom(ByteArrayInputStream(ciphertext))
            fail("Expected CorruptionException for tampered ciphertext")
        } catch (_: CorruptionException) {
            // Expected
        }
    }

    @Test
    fun aadMismatchThrowsCorruptionException() = runBlocking {
        val aead = createInMemoryAead()
        val writer = EncryptedPairingSerializer(aeadProvider = { aead }, aad = "aad_v1".toByteArray())
        val reader = EncryptedPairingSerializer(aeadProvider = { aead }, aad = "aad_v2".toByteArray())
        val out = ByteArrayOutputStream()
        writer.writeTo(PairingStoreState(clientDeviceId = "dev-1"), out)

        try {
            reader.readFrom(ByteArrayInputStream(out.toByteArray()))
            fail("Expected CorruptionException for AAD mismatch")
        } catch (_: CorruptionException) {
            // Expected
        }
    }

    @Test
    fun wrongKeyThrowsCorruptionException() = runBlocking {
        val writer = EncryptedPairingSerializer(aeadProvider = { createInMemoryAead() })
        val reader = EncryptedPairingSerializer(aeadProvider = { createInMemoryAead() })
        val out = ByteArrayOutputStream()
        writer.writeTo(PairingStoreState(clientDeviceId = "dev-1"), out)

        try {
            reader.readFrom(ByteArrayInputStream(out.toByteArray()))
            fail("Expected CorruptionException for wrong Tink key")
        } catch (_: CorruptionException) {
            // Expected
        }
    }

    @Test
    fun sanitizePairingStateDropsMissingCertAndInvalidEndpoints() {
        val state = PairingStoreState(
            clientDeviceId = "client-1",
            pairedDecks = listOf(
                PairedDeck(
                    daemonId = "missing-cert",
                    deviceName = "old-pc",
                    lastKnownEndpoint = "192.168.1.5:8765",
                    authToken = "tok",
                    certFingerprintSha256 = null
                ),
                PairedDeck(
                    daemonId = "bad-endpoint",
                    deviceName = "laptop",
                    lastKnownEndpoint = "fe80::1%wlan0:8765",
                    authToken = "tok",
                    certFingerprintSha256 = "abcd"
                ),
                PairedDeck(
                    daemonId = "valid",
                    deviceName = "archlinux",
                    lastKnownEndpoint = "192.168.1.7:8765",
                    authToken = "tok",
                    certFingerprintSha256 = "ef01"
                )
            )
        )

        val result = sanitizePairingState(state)
        assertEquals(1, result.purgedMissingCertCount)
        assertEquals(1, result.clearedInvalidEndpointCount)
        assertEquals(2, result.state.pairedDecks.size)
        assertEquals("", result.state.pairedDecks.first { it.daemonId == "bad-endpoint" }.lastKnownEndpoint)
        assertTrue(result.state.pairedDecks.any { it.daemonId == "valid" })
    }
}

package dev.desx.connection

import dev.desx.pairing.QrPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsPinningTrustManagerTest {

    @Test
    fun testNormalizeFingerprint() {
        val raw = "AA:BB:cc:11:22:33"
        val normalized = TlsPinningTrustManager.normalizeFingerprint(raw)
        assertEquals("AABBCC112233", normalized)
    }

    @Test
    fun testQrPayloadParsingWithFingerprint() {
        val json = """
            {
                "endpoint": "192.168.1.50:8765",
                "daemon_id": "test-daemon-uuid",
                "device_name": "Arch Laptop",
                "pairing_token": "token-12345",
                "expires_at": 9999999999,
                "cert_fingerprint_sha256": "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
            }
        """.trimIndent()

        val parsed = QrPayload.parse(json)
        assertTrue(parsed.isSuccess)
        val payload = parsed.getOrThrow()
        assertEquals("192.168.1.50:8765", payload.endpoint)
        assertEquals("test-daemon-uuid", payload.daemonId)
        assertEquals("Arch Laptop", payload.deviceName)
        assertFalse(payload.isExpired)
        assertNotNull(payload.certFingerprintSha256)
        assertEquals("AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99", payload.certFingerprintSha256)
    }

    @Test
    fun testQrPayloadExpiredDetection() {
        val expiredJson = """
            {
                "endpoint": "192.168.1.50:8765",
                "daemon_id": "test-daemon-uuid",
                "device_name": "Arch Laptop",
                "pairing_token": "token-12345",
                "expires_at": 1000000000,
                "cert_fingerprint_sha256": "AA:BB:CC"
            }
        """.trimIndent()
        val parsed = QrPayload.parse(expiredJson)
        assertTrue(parsed.isSuccess)
        assertTrue(parsed.getOrThrow().isExpired)
    }

    @Test
    fun testLegacyPairedDeckFiltering() {
        val legacyDeck = dev.desx.pairing.PairedDeck(
            daemonId = "id-1",
            deviceName = "Old Deck",
            lastKnownEndpoint = "192.168.1.1:8765",
            certFingerprintSha256 = null
        )
        val validDeck = dev.desx.pairing.PairedDeck(
            daemonId = "id-2",
            deviceName = "Secure Deck",
            lastKnownEndpoint = "192.168.1.2:8765",
            certFingerprintSha256 = "AA:BB:CC",
            clientCertFingerprintSha256 = "11:22:33"
        )
        val all = listOf(legacyDeck, validDeck)
        val filtered = all.filter { !it.certFingerprintSha256.isNullOrBlank() }
        assertEquals(1, filtered.size)
        assertEquals("id-2", filtered[0].daemonId)
    }

    @Test
    fun testClientKeyManagerSanitizeCommonName() {
        assertEquals("phone-uuid-1234", ClientKeyManager.sanitizeCommonName("phone-uuid-1234"))
        assertEquals("abcCNevil123", ClientKeyManager.sanitizeCommonName("abc,CN=evil/123"))
        assertEquals("mconnect-android", ClientKeyManager.sanitizeCommonName("   "))
    }
}

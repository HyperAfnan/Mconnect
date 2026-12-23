package dev.desx.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessAdbProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun deserializesWirelessAdbStateEvent() {
        val raw = """
            {
              "enabled": true,
              "connected": true,
              "endpoint": "192.168.29.40:41235",
              "state": "connected",
              "message": "Connected to 192.168.29.40:41235"
            }
        """.trimIndent()
        val parsed = json.decodeFromString(AdbWirelessStateData.serializer(), raw)
        assertTrue(parsed.enabled)
        assertTrue(parsed.connected)
        assertEquals("192.168.29.40:41235", parsed.endpoint)
        assertEquals("connected", parsed.state)
    }

    @Test
    fun deserializesSetEnabledEvent() {
        val raw = """{"enabled": false}"""
        val parsed = json.decodeFromString(AdbWirelessSetEnabledEventData.serializer(), raw)
        assertFalse(parsed.enabled)
    }

    @Test
    fun serializesReportPayloadWithSnakeCase() {
        val payload = AdbWirelessReportPayload(
            enabled = false,
            permissionGranted = false,
            error = "WRITE_SECURE_SETTINGS permission is not granted"
        )
        val encoded = json.encodeToString(AdbWirelessReportPayload.serializer(), payload)
        assertTrue(encoded.contains("\"permission_granted\":false"))
        assertTrue(encoded.contains("\"enabled\":false"))
    }
}

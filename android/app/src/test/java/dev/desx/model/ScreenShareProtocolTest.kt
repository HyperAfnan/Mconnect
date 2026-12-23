package dev.desx.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenShareProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun deserializesActiveScreenShareState() {
        val raw = """
            {
              "active": true,
              "serial": "adb-LBN75TE6ZXMFDAYD-j5EzQt._adb-tls-connect._tcp",
              "endpoint": "192.168.29.40:46845",
              "pid": 12345,
              "state": "active",
              "message": "Sharing screen from 192.168.29.40:46845"
            }
        """.trimIndent()
        val parsed = json.decodeFromString(ScreenShareStateData.serializer(), raw)
        assertTrue(parsed.active)
        assertEquals("192.168.29.40:46845", parsed.endpoint)
        assertEquals(12345L, parsed.pid)
        assertEquals("active", parsed.state)
    }

    @Test
    fun deserializesIdleDefaults() {
        val parsed = json.decodeFromString(ScreenShareStateData.serializer(), "{}")
        assertFalse(parsed.active)
        assertEquals("idle", parsed.state)
    }
}

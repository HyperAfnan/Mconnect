package dev.desx.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolSerializationTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun testCommandResultPayloadDecodesWithAndWithoutData() {
        val withoutData = json.decodeFromString<CommandResultPayload>(
            """{"success":true,"action":"audio_mute_toggle","message":"Toggled"}"""
        )
        assertTrue(withoutData.success)
        assertEquals("audio_mute_toggle", withoutData.action)
        assertEquals("Toggled", withoutData.message)
        assertNull(withoutData.data)

        val withData = json.decodeFromString<CommandResultPayload>(
            """{"success":true,"action":"clipboard_get","message":"Clipboard retrieved","data":{"text":"hello world","timestamp":1715421235000}}"""
        )
        assertTrue(withData.success)
        val parsed = json.decodeFromJsonElement<ClipboardGetResult>(withData.data!!)
        assertEquals("hello world", parsed.text)
        assertEquals(1715421235000L, parsed.timestamp)
    }
}

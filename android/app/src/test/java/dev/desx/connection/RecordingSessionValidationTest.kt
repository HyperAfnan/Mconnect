package dev.desx.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingSessionValidationTest {

    @Test
    fun acceptsValidRecordingSessionIds() {
        val uuid = "0123456789abcdef0123456789abcdef"
        assertTrue(DeckConnectionManager.isValidRecordingSessionId("vc_0_$uuid"))
        assertTrue(DeckConnectionManager.isValidRecordingSessionId("vc_1728871234_$uuid"))
        assertTrue(DeckConnectionManager.isValidRecordingSessionId("vc_12345678901234567890_$uuid"))
        // Legacy timestamp-only IDs remain accepted during transition
        assertTrue(DeckConnectionManager.isValidRecordingSessionId("vc_0"))
        assertTrue(DeckConnectionManager.isValidRecordingSessionId("vc_1728871234"))
        assertTrue(DeckConnectionManager.isValidRecordingSessionId("vc_12345678901234567890"))
    }

    @Test
    fun rejectsTraversalAndMalformedSessionIds() {
        val invalid = listOf(
            "",
            "vc_",
            "vc_abc",
            "vc_1728871234_0123456789ABCDEF0123456789ABCDEF", // uppercase hex
            "vc_1728871234_0123456789abcdef", // short uuid
            "vc_123456789012345678901",
            "vc_123456789012345678901_0123456789abcdef0123456789abcdef",
            "../vc_1",
            "vc_1/../../etc",
            "/tmp/vc_1",
            "vc_1\\2",
            "vc_1.opus",
            "vc_-1",
            "1728871234"
        )
        for (id in invalid) {
            assertFalse("Expected rejection for '$id'", DeckConnectionManager.isValidRecordingSessionId(id))
        }
    }

    @Test
    fun sha256HexMatchesKnownVector() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            DeckConnectionManager.sha256Hex(ByteArray(0))
        )
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            DeckConnectionManager.sha256Hex("hello".toByteArray(Charsets.UTF_8))
        )
    }
}

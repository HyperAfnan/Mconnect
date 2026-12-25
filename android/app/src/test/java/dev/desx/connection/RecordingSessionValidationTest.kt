package dev.desx.connection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingSessionValidationTest {

    @Test
    fun acceptsValidRecordingSessionIds() {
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
            "vc_123456789012345678901",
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
}

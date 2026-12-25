package dev.desx.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardSyncManagerTest {

    @Test
    fun utf8ByteLengthMatchesActualEncoding() {
        val samples = listOf(
            "",
            "hello world",
            "café",            // 2-byte UTF-8
            "नमस्ते",           // 3-byte UTF-8 (Devanagari)
            "日本語",           // 3-byte UTF-8 (CJK)
            "🚀🔥",            // 4-byte UTF-8 surrogate pairs
            "mix: a é अ 🚀\n\""
        )
        for (sample in samples) {
            val expected = sample.toByteArray(Charsets.UTF_8).size.toLong()
            assertEquals("Mismatch for '$sample'", expected, ClipboardSyncManager.utf8ByteLength(sample))
        }
    }

    @Test
    fun clipboardLimitUsesUtf8BytesNotUtf16Length() {
        val exactAscii = "a".repeat(ClipboardSyncManager.MAX_CLIPBOARD_TEXT_BYTES)
        assertTrue(ClipboardSyncManager.isWithinClipboardLimit(exactAscii))
        assertFalse(ClipboardSyncManager.isWithinClipboardLimit(exactAscii + "a"))

        // 400_000 3-byte chars = 400k UTF-16 code units, but 1_200_000 UTF-8 bytes (> 1 MiB)
        val multibyteOverLimit = "अ".repeat(400_000)
        assertTrue(multibyteOverLimit.length < ClipboardSyncManager.MAX_CLIPBOARD_TEXT_BYTES)
        assertFalse(ClipboardSyncManager.isWithinClipboardLimit(multibyteOverLimit))

        // 300_000 3-byte chars = 900_000 UTF-8 bytes (<= 1 MiB)
        val multibyteWithinLimit = "अ".repeat(300_000)
        assertTrue(ClipboardSyncManager.isWithinClipboardLimit(multibyteWithinLimit))
    }

    @Test
    fun wireLimitCatchesHeavyJsonEscapingExpansion() {
        // 700_000 newlines is <= 1 MiB raw UTF-8, but expands to 1_400_000 bytes as JSON (> 1.25 MiB)
        val heavyNewlines = "\n".repeat(700_000)
        assertTrue(ClipboardSyncManager.isWithinClipboardLimit(heavyNewlines))
        assertFalse(ClipboardSyncManager.isWithinWireLimit(heavyNewlines))

        // 500_000 quotes expands to 1_000_000 bytes (+ 1024 envelope <= 1_310_720)
        val quotesWithinWire = "\"".repeat(500_000)
        assertTrue(ClipboardSyncManager.isWithinWireLimit(quotesWithinWire))

        // Control chars escape as \u00XX (6 bytes each)
        assertEquals(6L, ClipboardSyncManager.jsonEscapedUtf8ByteLength("\u0001"))
        assertEquals(2L, ClipboardSyncManager.jsonEscapedUtf8ByteLength("\n"))
        assertEquals(2L, ClipboardSyncManager.jsonEscapedUtf8ByteLength("\\"))
        assertEquals(2L, ClipboardSyncManager.jsonEscapedUtf8ByteLength("\""))
    }
}

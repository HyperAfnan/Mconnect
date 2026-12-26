package dev.desx.clipboard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.UUID

class ClipboardImageTransferTest {

    private fun tinyPngBytes(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
        0x89.toByte()
    )

    @Test
    fun mimeAllowlistAndMagicBytes() {
        assertTrue(ClipboardImageTransfer.isAllowedMime("image/png"))
        assertTrue(ClipboardImageTransfer.isAllowedMime("image/jpeg; charset=binary"))
        assertTrue(ClipboardImageTransfer.isAllowedMime("image/webp"))
        assertTrue(ClipboardImageTransfer.isAllowedMime("image/gif"))
        assertFalse(ClipboardImageTransfer.isAllowedMime("image/svg+xml"))
        assertFalse(ClipboardImageTransfer.isAllowedMime("text/plain"))

        val png = tinyPngBytes()
        assertTrue(ClipboardImageTransfer.validateMagicBytes("image/png", png))
        assertFalse(ClipboardImageTransfer.validateMagicBytes("image/jpeg", png))
        assertFalse(ClipboardImageTransfer.validateMagicBytes("image/svg+xml", "<svg/>".toByteArray()))
        assertTrue(ClipboardImageTransfer.validateMagicBytes("image/jpeg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
        assertTrue(ClipboardImageTransfer.validateMagicBytes("image/gif", "GIF89a".toByteArray()))
        assertTrue(ClipboardImageTransfer.validateMagicBytes("image/webp", "RIFF1234WEBP".toByteArray()))
        assertFalse(ClipboardImageTransfer.validateMagicBytes("image/webp", "RIFF1234WAVE".toByteArray()))
    }

    @Test
    fun binaryFrameEncodeDecodeRoundTrip() {
        val id = UUID.randomUUID()
        val payload = ByteArray(100) { (it * 7).toByte() }
        val frame = ClipboardImageTransfer.encodeChunkFrame(id, 13, payload)
        assertEquals(ClipboardImageTransfer.HEADER_BYTES + 100, frame.size)

        val decoded = ClipboardImageTransfer.decodeChunkFrame(frame)
        assertNotNull(decoded)
        assertEquals(id, decoded!!.transferId)
        assertEquals(13, decoded.seq)
        assertArrayEquals(payload, decoded.payload)

        // Truncated header & wrong prefix rejected
        assertNull(ClipboardImageTransfer.decodeChunkFrame(frame.copyOf(ClipboardImageTransfer.HEADER_BYTES)))
        val wrongPrefix = frame.clone().apply { this[0] = 0x02 }
        assertNull(ClipboardImageTransfer.decodeChunkFrame(wrongPrefix))
    }

    @Test
    fun echoDigestTrackerTtlSuppression() {
        var now = 1000L
        val tracker = ClipboardSyncManager.Companion.EchoDigestTracker(ttlMs = 3000L) { now }
        tracker.record("ABCD".repeat(16))
        assertTrue(tracker.isSuppressed("abcd".repeat(16)))
        assertFalse(tracker.isSuppressed("0000".repeat(16)))
        now = 4000L
        assertFalse(tracker.isSuppressed("abcd".repeat(16)))
    }

    @Test
    fun inboundSessionVerifiesSha256AndRejectsMismatch() {
        val dir = Files.createTempDirectory("mconnect-clipimg-test").toFile()
        try {
            val png = tinyPngBytes()
            val sha = ClipboardImageTransfer.sha256Hex(png)
            val id = UUID.randomUUID()
            val session = ClipboardImageTransfer.InboundImageSession.create(
                dir = dir,
                transferId = id,
                mime = "image/png",
                expectedSize = png.size.toLong(),
                expectedSha256 = sha,
                chunkSize = 16,
                totalChunks = 3,
                timestamp = 123L,
                maxImageBytes = ClipboardImageTransfer.DEFAULT_MAX_IMAGE_BYTES,
                initialActivityMs = 100L
            )
            assertTrue(session.append(0, png.copyOfRange(0, 16), 100L).isSuccess)
            assertTrue(session.append(1, png.copyOfRange(16, 32), 110L).isSuccess)
            assertTrue(session.append(2, png.copyOfRange(32, png.size), 120L).isSuccess)
            assertTrue(session.isComplete())

            val completed = session.finalize().getOrThrow()
            assertEquals(sha, completed.sha256)
            assertArrayEquals(png, completed.file.readBytes())
            assertTrue(completed.file.exists())

            // Mismatched SHA-256 deletes temp file
            val bad = ClipboardImageTransfer.InboundImageSession.create(
                dir = dir,
                transferId = UUID.randomUUID(),
                mime = "image/png",
                expectedSize = png.size.toLong(),
                expectedSha256 = "0".repeat(64),
                chunkSize = 64,
                totalChunks = 1,
                timestamp = 123L,
                maxImageBytes = ClipboardImageTransfer.DEFAULT_MAX_IMAGE_BYTES,
                initialActivityMs = 100L
            )
            assertTrue(bad.append(0, png, 100L).isSuccess)
            assertTrue(bad.finalize().isFailure)
            assertTrue(dir.listFiles()?.none { it.name.endsWith(".part") } == true)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun formatImageLabelIsReadable() {
        assertEquals("PNG · 512 B", ClipboardImageTransfer.formatImageLabel("image/png", 512))
        assertEquals("JPEG · 42 KB", ClipboardImageTransfer.formatImageLabel("image/jpeg", 42 * 1024))
        assertEquals("WebP · 2.5 MB", ClipboardImageTransfer.formatImageLabel("image/webp", (2.5 * 1024 * 1024).toLong()))
    }
}

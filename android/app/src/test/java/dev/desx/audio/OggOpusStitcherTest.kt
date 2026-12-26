package dev.desx.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class OggOpusStitcherTest {

    private fun buildOggPage(
        headerType: Int,
        granule: Long,
        serial: Int,
        seq: Int,
        payload: ByteArray
    ): ByteArray {
        val page = ByteArray(28 + payload.size)
        page[0] = 'O'.code.toByte()
        page[1] = 'g'.code.toByte()
        page[2] = 'g'.code.toByte()
        page[3] = 'S'.code.toByte()
        page[4] = 0 // version
        page[5] = headerType.toByte()
        OggOpusStitcher.setLongLE(page, 6, granule)
        OggOpusStitcher.setIntLE(page, 14, serial)
        OggOpusStitcher.setIntLE(page, 18, seq)
        page[26] = 1 // 1 segment
        page[27] = payload.size.toByte()
        System.arraycopy(payload, 0, page, 28, payload.size)
        OggOpusStitcher.recalculateCrc(page)
        return page
    }

    @Test
    fun parseOggPagesSkipsGarbageAndStopsOnTruncatedPage() {
        val p1 = buildOggPage(0x02, 0L, 111, 0, "OpusHead123".toByteArray(Charsets.US_ASCII))
        val p2 = buildOggPage(0x00, 960L, 111, 1, byteArrayOf(1, 2, 3, 4))
        val garbage = byteArrayOf(0x00, 0x11, 0x22)
        val truncated = byteArrayOf('O'.code.toByte(), 'g'.code.toByte(), 'g'.code.toByte(), 'S'.code.toByte(), 0)

        val stream = ByteArrayOutputStream().apply {
            write(garbage)
            write(p1)
            write(p2)
            write(truncated)
        }.toByteArray()

        val pages = OggOpusStitcher.parseOggPages(stream)
        assertEquals(2, pages.size)
        assertEquals(111, OggOpusStitcher.getIntLE(pages[0], 14))
        assertEquals(1, OggOpusStitcher.getIntLE(pages[1], 18))
    }

    @Test
    fun detectsOpusHeaderPagesAndRegularAudioPages() {
        val bosHead = buildOggPage(0x02, 0L, 1, 0, "OpusHead000".toByteArray(Charsets.US_ASCII))
        val tags = buildOggPage(0x00, 0L, 1, 1, "OpusTags000".toByteArray(Charsets.US_ASCII))
        val audio = buildOggPage(0x00, 960L, 1, 2, ByteArray(16) { it.toByte() })

        assertTrue(OggOpusStitcher.isOpusHeaderPage(bosHead))
        assertTrue(OggOpusStitcher.isOpusHeaderPage(tags))
        assertFalse(OggOpusStitcher.isOpusHeaderPage(audio))
    }

    @Test
    fun recalculateCrcMatchesZeroedChecksumComputation() {
        val page = buildOggPage(0x00, 1920L, 42, 3, ByteArray(12) { 0x5A })
        val storedCrc = OggOpusStitcher.getIntLE(page, 22)
        val copy = page.copyOf()
        OggOpusStitcher.setIntLE(copy, 22, 0)
        assertEquals(OggOpusStitcher.calculateCrc(copy, 0, copy.size), storedCrc)
    }

    @Test
    fun tryUnifyStreamsSkipsSubsequentHeadersAndUnifiesSerialSeqGranuleAndEos() {
        val dir = Files.createTempDirectory("mconnect-ogg-test").toFile()
        try {
            val c0 = dir.resolve("chunk_0000.opus")
            val c1 = dir.resolve("chunk_0001.opus")

            val c0Bytes = ByteArrayOutputStream().apply {
                write(buildOggPage(0x02, 0L, 1001, 0, "OpusHead000".toByteArray(Charsets.US_ASCII)))
                write(buildOggPage(0x00, 0L, 1001, 1, "OpusTags000".toByteArray(Charsets.US_ASCII)))
                write(buildOggPage(0x04, 4800L, 1001, 2, ByteArray(10) { 1 })) // EOS on chunk 0
            }.toByteArray()

            val c1Bytes = ByteArrayOutputStream().apply {
                write(buildOggPage(0x02, 0L, 2002, 0, "OpusHead000".toByteArray(Charsets.US_ASCII)))
                write(buildOggPage(0x00, 0L, 2002, 1, "OpusTags000".toByteArray(Charsets.US_ASCII)))
                write(buildOggPage(0x00, 960L, 2002, 2, ByteArray(10) { 2 }))
                write(buildOggPage(0x04, 1920L, 2002, 3, ByteArray(10) { 3 }))
            }.toByteArray()

            c0.writeBytes(c0Bytes)
            c1.writeBytes(c1Bytes)

            val out = ByteArrayOutputStream()
            assertTrue(OggOpusStitcher.tryUnifyStreams(listOf(c0, c1), out))

            val unified = OggOpusStitcher.parseOggPages(out.toByteArray())
            // Chunk 0 (3 pages) + chunk 1 audio only (2 pages) = 5 pages total
            assertEquals(5, unified.size)

            // Serial unified to chunk 0 (1001), sequence strictly monotonic 0..4
            for (i in unified.indices) {
                assertEquals(1001, OggOpusStitcher.getIntLE(unified[i], 14))
                assertEquals(i, OggOpusStitcher.getIntLE(unified[i], 18))
            }

            // Granule offset accumulated from chunk 0 max (4800)
            assertEquals(4800L, OggOpusStitcher.getLongLE(unified[2], 6))
            assertEquals(4800L + 960L, OggOpusStitcher.getLongLE(unified[3], 6))
            assertEquals(4800L + 1920L, OggOpusStitcher.getLongLE(unified[4], 6))

            // EOS cleared on intermediate pages (including chunk 0's last page) and set only on final page
            for (i in 0 until 4) {
                assertEquals(0, unified[i][5].toInt() and 0x04)
            }
            assertEquals(0x04, unified[4][5].toInt() and 0x04)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writeStitchedChunksReportsFallbackWithoutDuplicatingPartialOutput() {
        val dir = Files.createTempDirectory("mconnect-ogg-fallback-test").toFile()
        try {
            val c0 = dir.resolve("chunk_0000.opus")
            val c1 = dir.resolve("chunk_0001.opus")
            val staged = dir.resolve("staged.opus")

            val c0Bytes = buildOggPage(0x02, 0L, 1001, 0, "OpusHead000".toByteArray(Charsets.US_ASCII))
            val c1Bytes = buildOggPage(0x04, 960L, 1001, 1, ByteArray(10) { 2 })
            c0.writeBytes(c0Bytes)
            c1.writeBytes(c1Bytes)

            val usedFallback = OggOpusStitcher.writeStitchedChunks(listOf(c0, c1), staged) { _, out ->
                // Simulate a mid-stream unification failure after writing partial bytes
                out.write("PARTIAL".toByteArray(Charsets.US_ASCII))
                false
            }

            assertTrue("Expected fallback flag", usedFallback)
            assertEquals((c0Bytes + c1Bytes).toList(), staged.readBytes().toList())
            assertTrue("Source chunks must remain untouched", c0.exists() && c1.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writeStitchedChunksReturnsFalseOnCleanUnification() {
        val dir = Files.createTempDirectory("mconnect-ogg-clean-test").toFile()
        try {
            val c0 = dir.resolve("chunk_0000.opus")
            val staged = dir.resolve("staged.opus")
            val c0Bytes = ByteArrayOutputStream().apply {
                write(buildOggPage(0x02, 0L, 1001, 0, "OpusHead000".toByteArray(Charsets.US_ASCII)))
                write(buildOggPage(0x00, 0L, 1001, 1, "OpusTags000".toByteArray(Charsets.US_ASCII)))
                write(buildOggPage(0x04, 4800L, 1001, 2, ByteArray(10) { 1 }))
            }.toByteArray()
            c0.writeBytes(c0Bytes)

            val usedFallback = OggOpusStitcher.writeStitchedChunks(listOf(c0), staged)
            assertFalse(usedFallback)
            assertTrue(staged.exists())
            assertEquals(3, OggOpusStitcher.parseOggPages(staged.readBytes()).size)
        } finally {
            dir.deleteRecursively()
        }
    }
}

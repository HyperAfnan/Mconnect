package dev.desx.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ApkDownloaderTest {

    @Test
    fun computesKnownSha256Digest() {
        val file = File.createTempFile("mconnect-apk-test", ".bin")
        try {
            file.writeBytes("hello".toByteArray())
            assertEquals(
                "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                ApkDownloader.sha256Hex(file)
            )
        } finally {
            file.delete()
        }
    }

    @Test
    fun verifiesMatchingChecksumAndRejectsMismatch() {
        val file = File.createTempFile("mconnect-apk-test", ".bin")
        try {
            file.writeBytes("hello".toByteArray())
            val expected = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
            assertTrue(ApkDownloader.verifyChecksum(file, expected.uppercase()))
            assertFalse(ApkDownloader.verifyChecksum(file, "0".repeat(64)))
            assertFalse(ApkDownloader.verifyChecksum(file, "not-a-hash"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun sanitizesVersionForFilename() {
        assertEquals("v0.2.0-rc.1", ApkDownloader.sanitizeVersion("v0.2.0-rc.1"))
        assertEquals("0.2.0_dev", ApkDownloader.sanitizeVersion("0.2.0/dev"))
        assertEquals("unknown", ApkDownloader.sanitizeVersion("   "))
        assertEquals("mconnect-0.2.0.apk", "mconnect-${ApkDownloader.sanitizeVersion("0.2.0")}.apk")
    }
}

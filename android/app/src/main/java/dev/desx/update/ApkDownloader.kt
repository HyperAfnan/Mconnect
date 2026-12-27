package dev.desx.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Downloads release APKs into a private cache directory while hashing the stream,
 * then verifies the SHA-256 digest against the release's SHA256SUMS.txt.
 */
class ApkDownloader(
    val baseDir: File,
    private val client: OkHttpClient,
    private val userAgent: String,
    private val maxBytes: Long = MAX_APK_BYTES
) {

    fun destinationFor(versionName: String): File =
        File(baseDir, "mconnect-${sanitizeVersion(versionName)}.apk")

    fun pruneStale(keep: File?) {
        val files = baseDir.listFiles() ?: return
        for (file in files) {
            if (keep != null && file.absolutePath == keep.absolutePath) continue
            runCatching { file.delete() }
        }
    }

    suspend fun downloadAndVerify(
        info: UpdateInfo,
        checksumText: String,
        onProgress: (Float?) -> Unit,
        onVerifying: () -> Unit
    ): File = withContext(Dispatchers.IO) {
        if (!UpdatePolicy.isAllowedAssetUrl(info.apkUrl)) {
            throw IOException("Update download URL is not trusted")
        }
        val checksums = parseSha256Sums(checksumText)
        val expected = checksums[info.apkName]
            ?: throw IOException("Checksum missing for ${info.apkName.ifBlank { "release APK" }}")
        if (!baseDir.exists() && !baseDir.mkdirs()) {
            throw IOException("Could not create update cache directory")
        }
        val destination = destinationFor(info.versionName)
        pruneStale(keep = destination)
        val tmp = File(baseDir, "${destination.name}.part")
        runCatching { tmp.delete() }

        val request = Request.Builder()
            .url(info.apkUrl)
            .header("User-Agent", userAgent)
            .header("Accept", "application/octet-stream")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Download failed (${response.code})")
                }
                val body = response.body ?: throw IOException("Empty update download")
                val contentLength = body.contentLength()
                if (contentLength > maxBytes) {
                    throw IOException("Update package is larger than expected")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var total = 0L
                onProgress(0f)
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE_BYTES)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > maxBytes) {
                                throw IOException("Update package is larger than expected")
                            }
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            if (contentLength > 0L) {
                                onProgress(total.toFloat() / contentLength.toFloat())
                            }
                        }
                        output.fd.sync()
                    }
                }
                onVerifying()
                val actual = digest.digest().toHexString()
                if (actual != expected.lowercase()) {
                    throw IOException("Downloaded update failed checksum verification")
                }
                if (destination.exists()) destination.delete()
                if (!tmp.renameTo(destination)) {
                    throw IOException("Could not finalize update download")
                }
                destination
            }
        } catch (e: Throwable) {
            runCatching { tmp.delete() }
            throw e
        }
    }

    companion object {
        const val MAX_APK_BYTES = 100L * 1024L * 1024L
        private const val BUFFER_SIZE_BYTES = 32 * 1024

        fun sanitizeVersion(versionName: String): String {
            val cleaned = versionName.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
            return cleaned.take(64).ifBlank { "unknown" }
        }

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().toHexString()
        }

        fun verifyChecksum(file: File, expectedHex: String): Boolean {
            val normalized = expectedHex.trim().lowercase()
            if (normalized.length != 64) return false
            return sha256Hex(file) == normalized
        }

        private fun ByteArray.toHexString(): String {
            val chars = CharArray(size * 2)
            for (i in indices) {
                val value = this[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[value ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
            }
            return String(chars)
        }

        private const val HEX_CHARS = "0123456789abcdef"
    }
}

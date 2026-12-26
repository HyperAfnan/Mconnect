package dev.desx.clipboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.FileProvider
import dev.desx.model.ClipboardImageOfferData
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

data class DecodedImageChunk(
    val transferId: UUID,
    val seq: Int,
    val payload: ByteArray
)

data class CompletedImageResult(
    val transferId: UUID,
    val file: File,
    val mime: String,
    val sizeBytes: Long,
    val sha256: String,
    val timestamp: Long
)

data class SyncedClipboardImage(
    val uri: Uri,
    val mime: String,
    val sizeBytes: Long,
    val timestamp: Long,
    val direction: String,
    val sha256: String
)

/**
 * Handles framing, validation, bounded reassembly, compression (> 10 MiB), and
 * wipe-on-disconnect cache management for chunked `0x04` clipboard images.
 */
class ClipboardImageTransfer(
    private val context: Context,
    private val maxImageBytes: Int = DEFAULT_MAX_IMAGE_BYTES,
    private val maxRawImageBytes: Int = DEFAULT_MAX_RAW_IMAGE_BYTES
) {
    private val lock = Any()
    private var activeInbound: InboundImageSession? = null

    val cacheDir: File
        get() = File(context.cacheDir, CACHE_SUBDIR).apply { if (!exists()) mkdirs() }

    fun beginInbound(offer: ClipboardImageOfferData): Result<Unit> {
        val transferId = runCatching { UUID.fromString(offer.transferId) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid transfer_id UUID"))

        synchronized(lock) {
            activeInbound?.abort()
            activeInbound = null
            return runCatching {
                val session = InboundImageSession.create(
                    dir = cacheDir,
                    transferId = transferId,
                    mime = offer.mime,
                    expectedSize = offer.sizeBytes,
                    expectedSha256 = offer.sha256,
                    chunkSize = offer.chunkSize,
                    totalChunks = offer.totalChunks,
                    timestamp = offer.timestamp,
                    maxImageBytes = maxImageBytes
                )
                activeInbound = session
            }
        }
    }

    fun abortInbound(transferIdStr: String? = null) {
        synchronized(lock) {
            val active = activeInbound ?: return
            if (transferIdStr == null || active.transferId.toString().equals(transferIdStr, ignoreCase = true)) {
                active.abort()
                activeInbound = null
            }
        }
    }

    /**
     * Appends a `0x04` binary chunk. Returns a completed result when the final chunk
     * arrives and SHA-256 passes, or throws via [Result.failure] on integrity/bounds error.
     */
    fun appendChunk(frame: ByteArray): Result<CompletedImageResult?> {
        val chunk = decodeChunkFrame(frame)
            ?: return Result.failure(IllegalArgumentException("Malformed 0x04 clipboard image chunk"))

        synchronized(lock) {
            val active = activeInbound ?: return Result.success(null)
            if (active.transferId != chunk.transferId) return Result.success(null)
            if (active.isExpired(SystemClock.elapsedRealtime())) {
                active.abort()
                activeInbound = null
                return Result.failure(IllegalStateException("Transfer timed out"))
            }

            val appendRes = active.append(chunk.seq, chunk.payload, SystemClock.elapsedRealtime())
            if (appendRes.isFailure) {
                active.abort()
                activeInbound = null
                return Result.failure(appendRes.exceptionOrNull()!!)
            }

            if (!active.isComplete()) {
                return Result.success(null)
            }

            activeInbound = null
            val finalized = active.finalize()
            if (finalized.isSuccess) {
                pruneExcept(finalized.getOrThrow().file)
            }
            return finalized
        }
    }

    fun toContentUri(file: File): Uri {
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    /**
     * Wipes active transfers and deletes every cached clipboard image file (privacy on disconnect).
     */
    fun clearCache() {
        synchronized(lock) {
            activeInbound?.abort()
            activeInbound = null
            val dir = File(context.cacheDir, CACHE_SUBDIR)
            if (dir.exists()) {
                dir.listFiles()?.forEach { file ->
                    runCatching { file.delete() }
                }
            }
        }
    }

    private fun pruneExcept(keep: File) {
        val dir = File(context.cacheDir, CACHE_SUBDIR)
        val keepPath = keep.canonicalPath
        dir.listFiles()?.forEach { file ->
            if (runCatching { file.canonicalPath != keepPath }.getOrDefault(true)) {
                runCatching { file.delete() }
            }
        }
    }

    fun readAndPrepareOutbound(uri: Uri, claimedMime: String?): Result<PreparedOutboundImage> {
        val resolvedMime = normalizeMime(
            claimedMime ?: context.contentResolver.getType(uri) ?: return Result.failure(
                IllegalArgumentException("Unknown image MIME type")
            )
        )
        if (!isAllowedMime(resolvedMime)) {
            return Result.failure(IllegalArgumentException("Unsupported image MIME: $resolvedMime"))
        }

        val rawBytes = readBoundedUriBytes(context, uri, maxRawImageBytes)
            ?: return Result.failure(IllegalStateException("Image is empty or exceeds ${maxRawImageBytes / (1024 * 1024)} MB raw limit"))

        if (!validateMagicBytes(resolvedMime, rawBytes)) {
            return Result.failure(IllegalArgumentException("Image header does not match MIME $resolvedMime"))
        }

        val (wireBytes, wireMime) = compressIfNeeded(rawBytes, resolvedMime, maxImageBytes)
            ?: return Result.failure(IllegalStateException("Unable to compress image below ${maxImageBytes / (1024 * 1024)} MB"))

        val sha256 = sha256Hex(wireBytes)
        val transferId = UUID.randomUUID()
        val totalChunks = (wireBytes.size + CHUNK_BYTES - 1) / CHUNK_BYTES
        val offer = ClipboardImageOfferData(
            transferId = transferId.toString(),
            mime = wireMime,
            sizeBytes = wireBytes.size.toLong(),
            sha256 = sha256,
            chunkSize = CHUNK_BYTES,
            totalChunks = totalChunks,
            timestamp = System.currentTimeMillis(),
            source = "phone"
        )
        return Result.success(PreparedOutboundImage(transferId, wireBytes, offer))
    }

    fun readBoundedUriBytes(context: Context, uri: Uri, maxBytes: Int): ByteArray? {
        return context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) {
                    Log.w(TAG, "Clipboard image exceeds raw cap ($maxBytes bytes)")
                    return null
                }
                out.write(buf, 0, n)
            }
            if (total == 0) null else out.toByteArray()
        }
    }

    private fun compressIfNeeded(rawBytes: ByteArray, mime: String, maxBytes: Int): Pair<ByteArray, String>? {
        if (rawBytes.size <= maxBytes) {
            return rawBytes to mime
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val origW = bounds.outWidth
        val origH = bounds.outHeight
        if (origW <= 0 || origH <= 0) return null

        val maxDims = intArrayOf(maxOf(origW, origH), 2560, 1920, 1280)
        val qualities = intArrayOf(85, 72, 58)
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }

        for (targetDim in maxDims) {
            var sample = 1
            while (origW / sample > targetDim * 2 || origH / sample > targetDim * 2) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: continue
            val scaled = if (decoded.width > targetDim || decoded.height > targetDim) {
                val ratio = minOf(targetDim.toFloat() / decoded.width, targetDim.toFloat() / decoded.height)
                val w = (decoded.width * ratio).toInt().coerceAtLeast(1)
                val h = (decoded.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, w, h, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            try {
                for (q in qualities) {
                    val out = ByteArrayOutputStream()
                    if (scaled.compress(format, q, out) && out.size() <= maxBytes) {
                        return out.toByteArray() to "image/webp"
                    }
                }
            } finally {
                scaled.recycle()
            }
        }
        return null
    }

    data class PreparedOutboundImage(
        val transferId: UUID,
        val bytes: ByteArray,
        val offer: ClipboardImageOfferData
    )

    internal class InboundImageSession private constructor(
        val transferId: UUID,
        private val mime: String,
        private val expectedSize: Long,
        private val expectedSha256: String,
        private val chunkSize: Int,
        private val totalChunks: Int,
        private val timestamp: Long,
        private val partFile: File,
        private val finalFile: File,
        initialActivityMs: Long
    ) {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var outputStream: FileOutputStream? = FileOutputStream(partFile)
        private var nextSeq = 0
        private var receivedBytes = 0L
        private var lastActivityMs = initialActivityMs
        private var closed = false

        fun isExpired(nowMs: Long): Boolean = nowMs - lastActivityMs > INACTIVITY_TIMEOUT_MS

        fun isComplete(): Boolean = receivedBytes == expectedSize && nextSeq == totalChunks

        fun append(seq: Int, payload: ByteArray, nowMs: Long): Result<Unit> {
            if (seq != nextSeq) {
                return Result.failure(IllegalArgumentException("Out-of-order seq $seq (expected $nextSeq)"))
            }
            if (seq >= totalChunks) {
                return Result.failure(IllegalArgumentException("Extra chunk seq $seq >= $totalChunks"))
            }
            if (payload.isEmpty() || payload.size > chunkSize) {
                return Result.failure(IllegalArgumentException("Invalid chunk length ${payload.size}"))
            }
            if (receivedBytes + payload.size > expectedSize) {
                return Result.failure(IllegalArgumentException("Received bytes exceed offered size"))
            }
            if (seq == 0 && !validateMagicBytes(mime, payload)) {
                return Result.failure(IllegalArgumentException("Image header does not match MIME $mime"))
            }
            return runCatching {
                val out = outputStream ?: error("Transfer stream closed")
                out.write(payload)
                digest.update(payload)
                receivedBytes += payload.size
                nextSeq++
                lastActivityMs = nowMs
            }
        }

        fun finalize(): Result<CompletedImageResult> {
            if (!isComplete()) {
                abort()
                return Result.failure(IllegalStateException("Incomplete transfer"))
            }
            return runCatching {
                outputStream?.flush()
                outputStream?.close()
                outputStream = null
                closed = true

                val actualSha = digest.digest().toHexLower()
                if (!MessageDigest.isEqual(
                        expectedSha256.lowercase().toByteArray(Charsets.US_ASCII),
                        actualSha.toByteArray(Charsets.US_ASCII)
                    )
                ) {
                    runCatching { partFile.delete() }
                    error("SHA-256 mismatch on received clipboard image")
                }

                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                CompletedImageResult(
                    transferId = transferId,
                    file = finalFile,
                    mime = mime,
                    sizeBytes = receivedBytes,
                    sha256 = actualSha,
                    timestamp = timestamp
                )
            }.onFailure {
                abort()
            }
        }

        fun abort() {
            if (!closed) {
                runCatching { outputStream?.close() }
                outputStream = null
                closed = true
            }
            runCatching { partFile.delete() }
        }

        companion object {
            fun create(
                dir: File,
                transferId: UUID,
                mime: String,
                expectedSize: Long,
                expectedSha256: String,
                chunkSize: Int,
                totalChunks: Int,
                timestamp: Long,
                maxImageBytes: Int,
                initialActivityMs: Long = SystemClock.elapsedRealtime()
            ): InboundImageSession {
                val normMime = normalizeMime(mime)
                require(isAllowedMime(normMime)) { "Disallowed image MIME: $normMime" }
                require(expectedSize in 1..maxImageBytes.toLong()) {
                    "Image size $expectedSize exceeds limit $maxImageBytes"
                }
                require(expectedSha256.length == 64 && expectedSha256.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
                    "Invalid SHA-256 digest"
                }
                require(chunkSize in 1..CHUNK_BYTES) { "Invalid chunk size $chunkSize" }
                val expectedChunks = ((expectedSize + chunkSize - 1) / chunkSize).toInt()
                require(totalChunks == expectedChunks) {
                    "total_chunks mismatch: got $totalChunks, expected $expectedChunks"
                }

                if (!dir.exists()) dir.mkdirs()
                val safeName = transferId.toString().replace("-", "")
                val partFile = File(dir, "$safeName.part")
                val finalFile = File(dir, "$safeName.${extensionForMime(normMime)}")
                if (partFile.exists()) partFile.delete()
                return InboundImageSession(
                    transferId = transferId,
                    mime = normMime,
                    expectedSize = expectedSize,
                    expectedSha256 = expectedSha256.lowercase(),
                    chunkSize = chunkSize,
                    totalChunks = totalChunks,
                    timestamp = timestamp,
                    partFile = partFile,
                    finalFile = finalFile,
                    initialActivityMs = initialActivityMs
                )
            }
        }
    }

    companion object {
        private const val TAG = "ClipboardImageTx"
        private const val CACHE_SUBDIR = "clipboard_images"
        const val FRAME_CLIPBOARD_IMAGE: Byte = 0x04
        const val HEADER_BYTES = 1 + 16 + 4
        const val CHUNK_BYTES = 32 * 1024
        const val MAX_FRAME_BYTES = HEADER_BYTES + CHUNK_BYTES
        const val DEFAULT_MAX_IMAGE_BYTES = 10 * 1024 * 1024
        const val DEFAULT_MAX_RAW_IMAGE_BYTES = 50 * 1024 * 1024
        const val INACTIVITY_TIMEOUT_MS = 15_000L

        val ALLOWED_MIMES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")

        fun normalizeMime(mime: String): String =
            mime.substringBefore(';').trim().lowercase()

        fun isAllowedMime(mime: String): Boolean = normalizeMime(mime) in ALLOWED_MIMES

        fun extensionForMime(mime: String): String = when (normalizeMime(mime)) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "bin"
        }

        fun formatImageLabel(mime: String, bytes: Long): String {
            val fmt = when (normalizeMime(mime)) {
                "image/png" -> "PNG"
                "image/jpeg" -> "JPEG"
                "image/webp" -> "WebP"
                "image/gif" -> "GIF"
                else -> "Image"
            }
            val size = when {
                bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
                bytes >= 1024L -> "${maxOf(1L, bytes / 1024L)} KB"
                else -> "$bytes B"
            }
            return "$fmt · $size"
        }

        fun validateMagicBytes(mime: String, bytes: ByteArray): Boolean = when (normalizeMime(mime)) {
            "image/png" -> bytes.size >= 8 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
                bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
                bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
            "image/jpeg" -> bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
            "image/gif" -> bytes.size >= 6 &&
                bytes.copyOfRange(0, 6).toString(Charsets.US_ASCII).let { it == "GIF87a" || it == "GIF89a" }
            "image/webp" -> bytes.size >= 12 &&
                bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF" &&
                bytes.copyOfRange(8, 12).toString(Charsets.US_ASCII) == "WEBP"
            else -> false
        }

        fun encodeChunkFrame(
            transferId: UUID,
            seq: Int,
            source: ByteArray,
            offset: Int = 0,
            length: Int = source.size - offset
        ): ByteArray {
            val out = ByteArray(HEADER_BYTES + length)
            val buf = ByteBuffer.wrap(out)
            buf.put(FRAME_CLIPBOARD_IMAGE)
            buf.putLong(transferId.mostSignificantBits)
            buf.putLong(transferId.leastSignificantBits)
            buf.putInt(seq)
            buf.put(source, offset, length)
            return out
        }

        fun decodeChunkFrame(frame: ByteArray): DecodedImageChunk? {
            if (frame.size <= HEADER_BYTES || frame.size > MAX_FRAME_BYTES) return null
            if (frame[0] != FRAME_CLIPBOARD_IMAGE) return null
            val buf = ByteBuffer.wrap(frame)
            buf.get() // prefix
            val msb = buf.long
            val lsb = buf.long
            val seq = buf.int
            if (seq < 0) return null
            val payload = ByteArray(frame.size - HEADER_BYTES)
            buf.get(payload)
            return DecodedImageChunk(UUID(msb, lsb), seq, payload)
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).toHexLower()

        private fun ByteArray.toHexLower(): String {
            val hex = "0123456789abcdef"
            val sb = StringBuilder(size * 2)
            for (b in this) {
                val v = b.toInt() and 0xFF
                sb.append(hex[v ushr 4])
                sb.append(hex[v and 0x0F])
            }
            return sb.toString()
        }
    }
}

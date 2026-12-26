package dev.desx.audio

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Pure Kotlin Ogg Opus stream stitcher and MediaStore exporter.
 *
 * Stitches segmented Opus chunks into a single, seamless, non-chained RFC 7845 Ogg Opus file
 * and saves it directly to the public phone Recordings directory (Recordings/MConnect/).
 */
object OggOpusStitcher {
    private const val TAG = "OggOpusStitcher"

    // Standard Ogg CRC-32 polynomial lookup table (0x04c11db7)
    private val OGG_CRC_TABLE = IntArray(256).apply {
        for (i in 0 until 256) {
            var r = i shl 24
            for (j in 0 until 8) {
                r = if ((r and -0x80000000) != 0) {
                    (r shl 1) xor 0x04c11db7
                } else {
                    r shl 1
                }
            }
            this[i] = r
        }
    }

    /**
     * Stitches [files] into [stagedFile]. Returns `true` when unification failed and
     * raw byte concatenation fallback was used (after truncating any partial output).
     */
    internal fun writeStitchedChunks(
        files: List<File>,
        stagedFile: File,
        unifier: (List<File>, OutputStream) -> Boolean = ::tryUnifyStreams
    ): Boolean {
        val unifiedOk = FileOutputStream(stagedFile, false).use { out ->
            val ok = unifier(files, out)
            out.flush()
            ok
        }
        if (unifiedOk) return false

        FileOutputStream(stagedFile, false).use { out ->
            for (file in files) {
                file.inputStream().use { it.copyTo(out) }
            }
            out.flush()
        }
        return true
    }

    /**
     * Stitches an ordered list of Opus chunks into a single unified file in Recordings/MConnect/.
     * Cleans up the temporary chunk files only when stream unification succeeds without fallback.
     *
     * @return Pair of (success: Boolean, savedPathOrWarning: String)
     */
    fun stitchToRecordings(
        context: Context,
        sessionId: String,
        chunkFiles: List<File>
    ): Pair<Boolean, String> {
        if (chunkFiles.isEmpty()) {
            return Pair(false, "No chunks to stitch")
        }

        val sortedFiles = chunkFiles.sortedBy { it.name }
        val fileName = "Discord_Call_${sessionId}.opus"
        var finalDisplayPath = "Recordings/MConnect/$fileName"
        var directFilePath: String? = null
        var outputUri: Uri? = null
        var outputStream: OutputStream? = null
        var stagedFile: File? = null

        try {
            // Stage output locally first so a mid-stream unification failure never corrupts
            // the MediaStore output with partially written pages before raw concat fallback.
            stagedFile = File.createTempFile("mconnect-stitch-", ".opus", context.cacheDir)
            val usedFallback = writeStitchedChunks(sortedFiles, stagedFile)

            // Prefer MediaStore on Android 10+ (API 29+) for scoped storage compliance
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val contentValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.TITLE, "Discord Call $sessionId")
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/ogg")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "Recordings/MConnect")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                outputUri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, contentValues)
                if (outputUri != null) {
                    outputStream = context.contentResolver.openOutputStream(outputUri)
                    Log.i(TAG, "Created MediaStore entry for $fileName: $outputUri")
                }
            }

            // Fallback to direct public filesystem or app storage if MediaStore wasn't available
            if (outputStream == null) {
                val recordingsDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Environment.DIRECTORY_RECORDINGS
                } else {
                    "Recordings"
                }
                val publicRecordings = File(Environment.getExternalStoragePublicDirectory(recordingsDir), "MConnect")
                if (!publicRecordings.exists()) publicRecordings.mkdirs()
                val targetFile = File(publicRecordings, fileName)
                outputStream = FileOutputStream(targetFile)
                directFilePath = targetFile.absolutePath
                finalDisplayPath = targetFile.absolutePath
                Log.i(TAG, "Using direct file stream: $finalDisplayPath")
            }

            outputStream.use { outStream ->
                stagedFile.inputStream().use { it.copyTo(outStream) }
                outStream.flush()
            }

            // Release pending state in MediaStore so file becomes immediately readable and indexed
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && outputUri != null) {
                val finishValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                context.contentResolver.update(outputUri, finishValues, null, null)
            } else if (directFilePath != null) {
                // Only scan real absolute paths for the direct-file fallback
                try {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(directFilePath),
                        arrayOf("audio/ogg", "audio/opus"),
                        null
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "MediaScanner notification error", e)
                }
            }

            if (usedFallback) {
                val warningPath = "$finalDisplayPath (fallback concat — source chunks retained)"
                Log.w(TAG, "Saved $fileName using raw concat fallback; keeping ${sortedFiles.size} source chunks")
                return Pair(true, warningPath)
            }

            // Delete temporary chunk files from cache only after clean stream unification
            for (file in sortedFiles) {
                try { file.delete() } catch (_: Exception) {}
            }
            try { sortedFiles.firstOrNull()?.parentFile?.delete() } catch (_: Exception) {}

            Log.i(TAG, "Successfully stitched ${sortedFiles.size} chunks into $finalDisplayPath")
            return Pair(true, finalDisplayPath)

        } catch (e: Exception) {
            Log.e(TAG, "Failed to stitch recording chunks", e)
            return Pair(false, e.localizedMessage ?: "Unknown error stitching recording")
        } finally {
            try { stagedFile?.delete() } catch (_: Exception) {}
        }
    }

    /**
     * Unifies multiple segmented Ogg Opus files into a single continuous logical bitstream.
     * Retains OpusHead & OpusTags from chunk 0, strips them from chunks 1..N,
     * unifies serial numbers, offsets granule positions, and updates page sequence numbers & CRC32.
     */
    internal fun tryUnifyStreams(files: List<File>, outputStream: OutputStream): Boolean {
        return try {
            var targetSerial = 0
            var globalSeq = 0
            var cumulativeGranuleOffset = 0L

            for (cIdx in files.indices) {
                val file = files[cIdx]
                val isLastChunk = (cIdx == files.size - 1)
                val rawBytes = file.readBytes()
                val pages = parseOggPages(rawBytes)
                if (pages.isEmpty()) continue

                if (cIdx == 0) {
                    // Chunk 0: capture target stream serial number
                    targetSerial = getIntLE(pages[0], 14)
                    var chunk0MaxGranule = 0L

                    for (pIdx in pages.indices) {
                        val page = pages[pIdx]
                        val isPageLast = (pIdx == pages.size - 1)

                        // Clear EOS flag on intermediate pages; set only if this is the only chunk and last page
                        var headerType = page[5].toInt() and 0xFF
                        if (isLastChunk && isPageLast) {
                            headerType = headerType or 0x04
                        } else {
                            headerType = headerType and 0x04.inv()
                        }
                        page[5] = headerType.toByte()

                        // Update sequence number
                        setIntLE(page, 18, globalSeq++)

                        // Track max granule
                        val gran = getLongLE(page, 6)
                        if (gran > chunk0MaxGranule) chunk0MaxGranule = gran

                        // Recalculate CRC
                        recalculateCrc(page)
                        outputStream.write(page)
                    }

                    cumulativeGranuleOffset = chunk0MaxGranule
                } else {
                    // Subsequent chunks: Skip page 0 (OpusHead) and page 1 (OpusTags)
                    // Identify Opus header pages:
                    val audioPages = pages.filter { page ->
                        !isOpusHeaderPage(page)
                    }

                    var chunkMaxGranule = 0L
                    for (aIdx in audioPages.indices) {
                        val page = audioPages[aIdx]
                        val isPageLast = (aIdx == audioPages.size - 1)

                        // Unify stream serial number
                        setIntLE(page, 14, targetSerial)

                        // Update sequence number
                        setIntLE(page, 18, globalSeq++)

                        // Offset granule position
                        val originalGranule = getLongLE(page, 6)
                        if (originalGranule > 0) {
                            val newGranule = originalGranule + cumulativeGranuleOffset
                            setLongLE(page, 6, newGranule)
                            if (originalGranule > chunkMaxGranule) chunkMaxGranule = originalGranule
                        }

                        // Header type: EOS only on very last page of last chunk; BOS never on audio pages
                        var headerType = page[5].toInt() and 0xFF
                        headerType = headerType and 0x02.inv() // clear BOS
                        if (isLastChunk && isPageLast) {
                            headerType = headerType or 0x04
                        } else {
                            headerType = headerType and 0x04.inv()
                        }
                        page[5] = headerType.toByte()

                        // Recalculate CRC
                        recalculateCrc(page)
                        outputStream.write(page)
                    }

                    cumulativeGranuleOffset += chunkMaxGranule
                }
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error in tryUnifyStreams", e)
            false
        }
    }

    /**
     * Determines whether an Ogg page is an OpusHead or OpusTags header page.
     */
    internal fun isOpusHeaderPage(page: ByteArray): Boolean {
        if (page.size < 35) return false
        val headerType = page[5].toInt() and 0xFF
        if ((headerType and 0x02) != 0) return true // BOS page is OpusHead

        val nSegs = page[26].toInt() and 0xFF
        val payloadOffset = 27 + nSegs
        if (payloadOffset + 8 <= page.size) {
            val magic = String(page, payloadOffset, 8, Charsets.US_ASCII)
            if (magic.startsWith("OpusHead") || magic.startsWith("OpusTags")) {
                return true
            }
        }
        return false
    }

    /**
     * Parses contiguous Ogg pages from raw binary data.
     */
    internal fun parseOggPages(data: ByteArray): List<ByteArray> {
        val pages = mutableListOf<ByteArray>()
        var pos = 0
        while (pos + 27 <= data.size) {
            // Check 'OggS' sync pattern
            if (data[pos] != 0x4F.toByte() || data[pos + 1] != 0x67.toByte() ||
                data[pos + 2] != 0x67.toByte() || data[pos + 3] != 0x53.toByte()
            ) {
                // Seek forward for sync if lost
                pos++
                continue
            }

            val nSegs = data[pos + 26].toInt() and 0xFF
            if (pos + 27 + nSegs > data.size) break

            var payloadLen = 0
            for (i in 0 until nSegs) {
                payloadLen += data[pos + 27 + i].toInt() and 0xFF
            }

            val pageLen = 27 + nSegs + payloadLen
            if (pos + pageLen > data.size) break

            val page = ByteArray(pageLen)
            System.arraycopy(data, pos, page, 0, pageLen)
            pages.add(page)
            pos += pageLen
        }
        return pages
    }

    internal fun recalculateCrc(page: ByteArray) {
        // Zero checksum field (bytes 22..25) before computing CRC
        setIntLE(page, 22, 0)
        val crc = calculateCrc(page, 0, page.size)
        setIntLE(page, 22, crc)
    }

    internal fun calculateCrc(bytes: ByteArray, offset: Int, length: Int): Int {
        var crc = 0
        for (i in offset until (offset + length)) {
            val b = bytes[i].toInt() and 0xFF
            crc = (crc shl 8) xor OGG_CRC_TABLE[((crc ushr 24) and 0xFF) xor b]
        }
        return crc
    }

    internal fun getIntLE(b: ByteArray, offset: Int): Int {
        return (b[offset].toInt() and 0xFF) or
                ((b[offset + 1].toInt() and 0xFF) shl 8) or
                ((b[offset + 2].toInt() and 0xFF) shl 16) or
                ((b[offset + 3].toInt() and 0xFF) shl 24)
    }

    internal fun setIntLE(b: ByteArray, offset: Int, value: Int) {
        b[offset] = (value and 0xFF).toByte()
        b[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        b[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        b[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    internal fun getLongLE(b: ByteArray, offset: Int): Long {
        var result = 0L
        for (i in 0 until 8) {
            result = result or ((b[offset + i].toLong() and 0xFFL) shl (i * 8))
        }
        return result
    }

    internal fun setLongLE(b: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) {
            b[offset + i] = ((value ushr (i * 8)) and 0xFFL).toByte()
        }
    }
}

package dev.desx.connection

import android.content.Context
import android.util.Base64
import android.util.Log
import dev.desx.audio.OggOpusStitcher
import dev.desx.model.DiscordRecordingChunkData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest

/**
 * Verifies, persists, acknowledges, and stitches chunked Discord VC recordings
 * delivered over the authenticated WebSocket channel.
 */
internal class RecordingChunkSync(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sendCommand: (String, JsonObject?) -> Unit,
    private val onSyncedCountAdvanced: (Int) -> Unit,
    private val onStitchResult: (String) -> Unit
) {
    private val chunkSaveMutex = Mutex()

    fun enqueueChunk(chunk: DiscordRecordingChunkData) {
        scope.launch(Dispatchers.IO) {
            try {
                chunkSaveMutex.withLock {
                    saveRecordingChunk(chunk)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to process recording chunk asynchronously", e)
            }
        }
    }

    private fun saveRecordingChunk(chunk: DiscordRecordingChunkData) {
        try {
            if (!isValidRecordingSessionId(chunk.sessionId) || chunk.chunkIndex < 0) {
                Log.w(TAG, "Rejected recording chunk with invalid session_id or chunk_index")
                return
            }
            val cacheBase = File(context.cacheDir, "recording_chunks")
            val sessionDir = File(cacheBase, chunk.sessionId)
            if (sessionDir.canonicalFile.parentFile != cacheBase.canonicalFile) {
                Log.w(TAG, "Rejected recording chunk escaping cache base directory")
                return
            }

            // Lightweight completion marker emitted when all chunks were already sent before stop.
            if (chunk.isLast && chunk.dataB64.isEmpty()) {
                stitchSessionChunks(sessionDir, chunk.sessionId, chunk.chunkIndex + 1)
                return
            }

            val decoded = Base64.decode(chunk.dataB64, Base64.DEFAULT)
            val actualSha = sha256Hex(decoded)
            val expectedSha = chunk.sha256?.lowercase()
            if (expectedSha != null && expectedSha != actualSha) {
                Log.e(
                    TAG,
                    "SHA-256 mismatch for chunk ${chunk.chunkIndex} of ${chunk.sessionId}; withholding ack"
                )
                return
            }

            sessionDir.mkdirs()
            val chunkFile = File(sessionDir, "chunk_${String.format("%04d", chunk.chunkIndex)}.opus")
            chunkFile.writeBytes(decoded)

            val newCount = chunk.chunkIndex + 1
            onSyncedCountAdvanced(newCount)
            Log.i(TAG, "Saved recording chunk ${chunk.chunkIndex} to ${chunkFile.absolutePath}")

            val ackParams = buildJsonObject {
                put("session_id", chunk.sessionId)
                put("chunk_index", chunk.chunkIndex)
                put("sha256", actualSha)
            }
            sendCommand("discord_chunk_ack", ackParams)

            if (chunk.isLast) {
                stitchSessionChunks(sessionDir, chunk.sessionId, newCount)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save recording chunk", e)
        }
    }

    private fun stitchSessionChunks(sessionDir: File, sessionId: String, expectedCount: Int) {
        val chunkFiles = sessionDir.listFiles { _, name -> name.endsWith(".opus") }?.toList() ?: emptyList()
        val (success, path) = OggOpusStitcher.stitchToRecordings(context, sessionId, chunkFiles)
        if (success) {
            onStitchResult("Call saved to $path ($expectedCount chunks)")
            Log.i(TAG, "Call recording stitched and saved to $path")
        } else {
            onStitchResult("Failed to stitch recording: $path")
            Log.e(TAG, "Stitching error: $path")
        }
    }

    companion object {
        private const val TAG = "RecordingChunkSync"
        // Accepts new UUID-suffixed session IDs (vc_<secs>_<uuid32>) and legacy vc_<secs> during transition.
        private val RECORDING_SESSION_ID_REGEX = Regex("^vc_[0-9]{1,20}(?:_[0-9a-f]{32})?$")

        internal fun isValidRecordingSessionId(sessionId: String): Boolean {
            return RECORDING_SESSION_ID_REGEX.matches(sessionId)
        }

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append("0123456789abcdef"[v ushr 4])
                sb.append("0123456789abcdef"[v and 0x0F])
            }
            return sb.toString()
        }
    }
}

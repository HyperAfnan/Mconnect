package dev.desx.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import dev.desx.connection.DeckConnectionManager
import dev.desx.model.ClipboardImageAbortData
import dev.desx.model.ClipboardImageOfferData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Manages bidirectional clipboard synchronization (text + chunked `0x04` images)
 * between Android and Arch Linux with loop suppression, sensitive filtering,
 * and wipe-on-disconnect image cache privacy.
 */
class ClipboardSyncManager(
    private val context: Context,
    private val connectionManager: DeckConnectionManager,
    private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "ClipboardSyncManager"
        private const val PREFS_NAME = "mconnect_clipboard_prefs"
        private const val KEY_SYNC_ENABLED = "clipboard_sync_enabled"
        private const val KEY_SKIP_SENSITIVE = "clipboard_skip_sensitive"
        private const val KEY_SYNC_IMAGES = "clipboard_sync_images"
        const val MAX_CLIPBOARD_TEXT_BYTES = 1_048_576 // 1 MiB UTF-8 payload limit
        const val MAX_WS_FRAME_BYTES = 1_310_720 // 1.25 MiB daemon incoming frame limit
        const val ECHO_SUPPRESSION_TTL_MS = 3_000L
        private const val CLIPBOARD_ENVELOPE_OVERHEAD_BYTES = 1024L

        internal class EchoHashTracker(
            private val ttlMs: Long = ECHO_SUPPRESSION_TTL_MS,
            private val clockMs: () -> Long
        ) {
            @Volatile
            private var storedHash: Long = 0L

            @Volatile
            private var expiresAtMs: Long = Long.MIN_VALUE

            @Synchronized
            fun record(hash: Long) {
                storedHash = hash
                expiresAtMs = clockMs() + ttlMs
            }

            @Synchronized
            fun isSuppressed(hash: Long): Boolean {
                val now = clockMs()
                if (now >= expiresAtMs) {
                    storedHash = 0L
                    expiresAtMs = Long.MIN_VALUE
                    return false
                }
                return hash == storedHash
            }
        }

        internal class EchoDigestTracker(
            private val ttlMs: Long = ECHO_SUPPRESSION_TTL_MS,
            private val clockMs: () -> Long
        ) {
            @Volatile
            private var storedDigest: String? = null

            @Volatile
            private var expiresAtMs: Long = Long.MIN_VALUE

            @Synchronized
            fun record(digest: String) {
                storedDigest = digest.lowercase()
                expiresAtMs = clockMs() + ttlMs
            }

            @Synchronized
            fun isSuppressed(digest: String): Boolean {
                val now = clockMs()
                if (now >= expiresAtMs) {
                    storedDigest = null
                    expiresAtMs = Long.MIN_VALUE
                    return false
                }
                return storedDigest == digest.lowercase()
            }
        }

        internal fun utf8ByteLength(text: String): Long {
            var bytes = 0L
            var i = 0
            while (i < text.length) {
                val c = text[i]
                bytes += when {
                    c.code <= 0x7F -> 1L
                    c.code <= 0x7FF -> 2L
                    Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                        i++
                        4L
                    }
                    else -> 3L
                }
                i++
            }
            return bytes
        }

        internal fun jsonEscapedUtf8ByteLength(text: String): Long {
            var bytes = 0L
            var i = 0
            while (i < text.length) {
                val c = text[i]
                bytes += when {
                    c == '"' || c == '\\' || c == '\b' || c == '\u000C' || c == '\n' || c == '\r' || c == '\t' -> 2L
                    c.code in 0x00..0x1F -> 6L
                    c.code <= 0x7F -> 1L
                    c.code <= 0x7FF -> 2L
                    Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                        i++
                        4L
                    }
                    else -> 3L
                }
                i++
            }
            return bytes
        }

        internal fun isWithinClipboardLimit(text: String, maxBytes: Int = MAX_CLIPBOARD_TEXT_BYTES): Boolean {
            return utf8ByteLength(text) <= maxBytes.toLong()
        }

        internal fun isWithinWireLimit(
            text: String,
            maxFrameBytes: Int = MAX_WS_FRAME_BYTES,
            envelopeOverheadBytes: Long = CLIPBOARD_ENVELOPE_OVERHEAD_BYTES
        ): Boolean {
            return jsonEscapedUtf8ByteLength(text) + envelopeOverheadBytes <= maxFrameBytes.toLong()
        }
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val clipboardManager: ClipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val imageTransfer = ClipboardImageTransfer(context)

    private val _isSyncEnabled = MutableStateFlow(prefs.getBoolean(KEY_SYNC_ENABLED, true))
    val isSyncEnabled: StateFlow<Boolean> = _isSyncEnabled.asStateFlow()

    private val _skipSensitive = MutableStateFlow(prefs.getBoolean(KEY_SKIP_SENSITIVE, true))
    val skipSensitive: StateFlow<Boolean> = _skipSensitive.asStateFlow()

    private val _syncImages = MutableStateFlow(prefs.getBoolean(KEY_SYNC_IMAGES, true))
    val syncImages: StateFlow<Boolean> = _syncImages.asStateFlow()

    private val _lastSyncedText = MutableStateFlow<String?>(null)
    val lastSyncedText: StateFlow<String?> = _lastSyncedText.asStateFlow()

    private val _lastSyncedImage = MutableStateFlow<SyncedClipboardImage?>(null)
    val lastSyncedImage: StateFlow<SyncedClipboardImage?> = _lastSyncedImage.asStateFlow()

    private val _lastSyncTimestamp = MutableStateFlow(0L)
    val lastSyncTimestamp: StateFlow<Long> = _lastSyncTimestamp.asStateFlow()

    private val _lastSyncDirection = MutableStateFlow<String>("idle") // "desktop", "phone", "idle"
    val lastSyncDirection: StateFlow<String> = _lastSyncDirection.asStateFlow()

    private val lastReceivedEcho = EchoHashTracker(ECHO_SUPPRESSION_TTL_MS) { SystemClock.elapsedRealtime() }
    private val lastSentEcho = EchoHashTracker(ECHO_SUPPRESSION_TTL_MS) { SystemClock.elapsedRealtime() }
    private val lastReceivedImageEcho = EchoDigestTracker(ECHO_SUPPRESSION_TTL_MS) { SystemClock.elapsedRealtime() }
    private val lastSentImageEcho = EchoDigestTracker(ECHO_SUPPRESSION_TTL_MS) { SystemClock.elapsedRealtime() }

    private var activeOutboundJob: Job? = null
    private var isForegroundListenerAttached = false
    private val primaryClipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!_isSyncEnabled.value) return@OnPrimaryClipChangedListener
        readAndSendCurrentClipboard(isAutoTrigger = true)
    }

    fun setSyncEnabled(enabled: Boolean) {
        _isSyncEnabled.value = enabled
        prefs.edit().putBoolean(KEY_SYNC_ENABLED, enabled).apply()
        Log.i(TAG, "Clipboard sync enabled set to: $enabled")
    }

    fun toggleSync(): Boolean {
        val next = !_isSyncEnabled.value
        setSyncEnabled(next)
        return next
    }

    fun setSkipSensitive(skip: Boolean) {
        _skipSensitive.value = skip
        prefs.edit().putBoolean(KEY_SKIP_SENSITIVE, skip).apply()
    }

    fun setSyncImages(enabled: Boolean) {
        _syncImages.value = enabled
        prefs.edit().putBoolean(KEY_SYNC_IMAGES, enabled).apply()
        if (!enabled) {
            activeOutboundJob?.cancel()
            activeOutboundJob = null
            imageTransfer.clearCache()
            _lastSyncedImage.value = null
        }
    }

    /**
     * Wipes cached clipboard images and active transfer state on disconnect.
     */
    fun onDisconnect() {
        activeOutboundJob?.cancel()
        activeOutboundJob = null
        imageTransfer.clearCache()
        _lastSyncedImage.value = null
        Log.d(TAG, "Cleared clipboard image cache on disconnect")
    }

    fun attachForegroundListener() {
        if (!isForegroundListenerAttached) {
            clipboardManager.addPrimaryClipChangedListener(primaryClipChangedListener)
            isForegroundListenerAttached = true
            Log.d(TAG, "Foreground clipboard listener attached")
        }
    }

    fun detachForegroundListener() {
        if (isForegroundListenerAttached) {
            clipboardManager.removePrimaryClipChangedListener(primaryClipChangedListener)
            isForegroundListenerAttached = false
            Log.d(TAG, "Foreground clipboard listener detached")
        }
    }

    fun onDesktopClipboardReceived(text: String, timestamp: Long) {
        if (!_isSyncEnabled.value) {
            Log.d(TAG, "Ignored desktop clipboard update (sync disabled)")
            return
        }

        if (text.isEmpty() || !isWithinClipboardLimit(text)) {
            Log.w(TAG, "Ignored empty or oversized desktop clipboard update (${utf8ByteLength(text)} bytes)")
            return
        }

        val textHash = computeHash(text)
        if (lastSentEcho.isSuppressed(textHash)) {
            Log.d(TAG, "Suppressed echo of locally sent clipboard update")
            return
        }

        lastReceivedEcho.record(textHash)
        _lastSyncedImage.value = null
        _lastSyncedText.value = text
        _lastSyncTimestamp.value = if (timestamp > 0) timestamp else System.currentTimeMillis()
        _lastSyncDirection.value = "desktop"

        mainHandler.post {
            try {
                val clipData = ClipData.newPlainText("MConnect", text)
                clipboardManager.setPrimaryClip(clipData)
                Log.i(TAG, "Applied desktop clipboard to Android (${text.length} chars)")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to apply clipboard on Android: ${e.message}")
            }
        }
    }

    fun onDesktopImageOffer(offer: ClipboardImageOfferData) {
        if (!_isSyncEnabled.value || !_syncImages.value) {
            connectionManager.sendClipboardImageAbort(offer.transferId, "Image sync disabled")
            return
        }
        if (lastSentImageEcho.isSuppressed(offer.sha256)) {
            Log.d(TAG, "Suppressed echo image offer from desktop")
            connectionManager.sendClipboardImageAbort(offer.transferId, "Echo suppressed")
            return
        }
        val res = imageTransfer.beginInbound(offer)
        if (res.isFailure) {
            val reason = res.exceptionOrNull()?.message ?: "Invalid image offer"
            Log.w(TAG, "Rejected clipboard image offer: $reason")
            connectionManager.sendClipboardImageAbort(offer.transferId, reason)
        }
    }

    fun onDesktopImageAbort(abort: ClipboardImageAbortData) {
        imageTransfer.abortInbound(abort.transferId)
        Log.d(TAG, "Aborted inbound clipboard image ${abort.transferId}: ${abort.reason}")
    }

    fun onDesktopImageChunk(frame: ByteArray) {
        if (!_isSyncEnabled.value || !_syncImages.value) return
        val res = imageTransfer.appendChunk(frame)
        if (res.isFailure) {
            val msg = res.exceptionOrNull()?.message ?: "Image chunk error"
            Log.w(TAG, "Inbound clipboard image failed: $msg")
            return
        }
        val completed = res.getOrNull() ?: return
        if (lastSentImageEcho.isSuppressed(completed.sha256)) {
            runCatching { completed.file.delete() }
            return
        }

        val uri = runCatching { imageTransfer.toContentUri(completed.file) }.getOrElse { err ->
            Log.e(TAG, "Failed creating FileProvider URI for clipboard image", err)
            connectionManager.sendClipboardImageAck(completed.transferId.toString(), false, err.message)
            return
        }

        lastReceivedImageEcho.record(completed.sha256)
        _lastSyncedText.value = null
        _lastSyncedImage.value = SyncedClipboardImage(
            uri = uri,
            mime = completed.mime,
            sizeBytes = completed.sizeBytes,
            timestamp = if (completed.timestamp > 0) completed.timestamp else System.currentTimeMillis(),
            direction = "desktop",
            sha256 = completed.sha256
        )
        _lastSyncTimestamp.value = if (completed.timestamp > 0) completed.timestamp else System.currentTimeMillis()
        _lastSyncDirection.value = "desktop"

        mainHandler.post {
            try {
                val clip = ClipData.newUri(context.contentResolver, "MConnect", uri)
                clipboardManager.setPrimaryClip(clip)
                Log.i(TAG, "Applied desktop clipboard image (${completed.mime}, ${completed.sizeBytes} bytes)")
                connectionManager.sendClipboardImageAck(completed.transferId.toString(), true, null)
            } catch (e: Exception) {
                Log.w(TAG, "Failed applying clipboard image on Android: ${e.message}")
                connectionManager.sendClipboardImageAck(completed.transferId.toString(), false, e.message)
            }
        }
    }

    /**
     * Reads current primary clip from Android in FIFO MIME order and sends text or image to desktop.
     */
    fun readAndSendCurrentClipboard(
        isAutoTrigger: Boolean = false,
        onOutcome: ((Boolean, String) -> Unit)? = null
    ): Boolean {
        return try {
            val clip = clipboardManager.primaryClip
            if (clip == null || clip.itemCount == 0) {
                onOutcome?.invoke(false, "Clipboard is empty")
                return false
            }

            val desc = clip.description
            if (_skipSensitive.value && isClipSensitive(desc)) {
                Log.d(TAG, "Skipping sensitive clip (password manager flagged)")
                onOutcome?.invoke(false, "Skipped sensitive content")
                return false
            }

            val item = clip.getItemAt(0)
            // FIFO MIME selection: inspect offered MIME types in order without cross-type priority.
            val mimeCount = desc?.mimeTypeCount ?: 0
            for (i in 0 until mimeCount) {
                val mime = ClipboardImageTransfer.normalizeMime(desc.getMimeType(i))
                if (ClipboardImageTransfer.isAllowedMime(mime) && item.uri != null && _syncImages.value) {
                    return sendClipboardImage(item.uri, mime, isAutoTrigger, onOutcome)
                }
                if (mime.startsWith("text/plain") || mime == ClipDescription.MIMETYPE_TEXT_PLAIN) {
                    break
                }
            }

            val itemUri = item.uri
            if (itemUri != null && _syncImages.value) {
                val resolved = runCatching { context.contentResolver.getType(itemUri) }.getOrNull()
                if (resolved != null && ClipboardImageTransfer.isAllowedMime(resolved)) {
                    return sendClipboardImage(itemUri, resolved, isAutoTrigger, onOutcome)
                }
            }

            val text = item.coerceToText(context)?.toString()
            if (text.isNullOrEmpty()) {
                onOutcome?.invoke(false, "No text or image in clipboard")
                return false
            }

            val hash = computeHash(text)
            if (isAutoTrigger && lastReceivedEcho.isSuppressed(hash)) {
                Log.d(TAG, "Suppressed resending clip received from desktop")
                onOutcome?.invoke(true, "Already in sync")
                return true
            }

            sendClipboard(text, onOutcome)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Clipboard URI access denied: ${e.message}")
            onOutcome?.invoke(false, "Clipboard access denied")
            false
        } catch (e: Exception) {
            Log.w(TAG, "Error reading clipboard: ${e.message}")
            onOutcome?.invoke(false, "Clipboard read error: ${e.message}")
            false
        }
    }

    private fun sendClipboardImage(
        uri: Uri,
        mime: String,
        isAutoTrigger: Boolean,
        onOutcome: ((Boolean, String) -> Unit)?
    ): Boolean {
        if (!connectionManager.capabilities.value.contains("clipboard_images")) {
            onOutcome?.invoke(false, "Desktop does not support clipboard images")
            return false
        }
        activeOutboundJob?.cancel()
        activeOutboundJob = scope.launch(Dispatchers.IO) {
            val preparedRes = runCatching {
                imageTransfer.readAndPrepareOutbound(uri, mime)
            }.getOrElse { Result.failure(it) }

            if (preparedRes.isFailure) {
                val msg = preparedRes.exceptionOrNull()?.message ?: "Failed to read image"
                Log.w(TAG, "Clipboard image send skipped: $msg")
                onOutcome?.invoke(false, msg)
                return@launch
            }

            val prepared = preparedRes.getOrThrow()
            if (isAutoTrigger && lastReceivedImageEcho.isSuppressed(prepared.offer.sha256)) {
                Log.d(TAG, "Suppressed resending image received from desktop")
                onOutcome?.invoke(true, "Already in sync")
                return@launch
            }

            lastSentImageEcho.record(prepared.offer.sha256)
            _lastSyncedText.value = null
            _lastSyncedImage.value = SyncedClipboardImage(
                uri = uri,
                mime = prepared.offer.mime,
                sizeBytes = prepared.offer.sizeBytes,
                timestamp = prepared.offer.timestamp,
                direction = "phone",
                sha256 = prepared.offer.sha256
            )
            _lastSyncTimestamp.value = prepared.offer.timestamp
            _lastSyncDirection.value = "phone"

            connectionManager.sendClipboardImageOffer(prepared.offer) { ok, msg ->
                if (!ok) {
                    Log.w(TAG, "Desktop rejected clipboard image offer: $msg")
                    onOutcome?.invoke(false, msg)
                    return@sendClipboardImageOffer
                }
                scope.launch(Dispatchers.IO) {
                    val bytes = prepared.bytes
                    var offset = 0
                    var seq = 0
                    while (offset < bytes.size) {
                        val len = minOf(ClipboardImageTransfer.CHUNK_BYTES, bytes.size - offset)
                        val frame = ClipboardImageTransfer.encodeChunkFrame(
                            transferId = prepared.transferId,
                            seq = seq,
                            source = bytes,
                            offset = offset,
                            length = len
                        )
                        if (!connectionManager.sendClipboardBinaryChunk(frame)) {
                            onOutcome?.invoke(false, "Disconnected during image send")
                            return@launch
                        }
                        offset += len
                        seq++
                    }
                    Log.i(TAG, "Sent clipboard image (${prepared.offer.mime}, ${bytes.size} bytes, $seq chunks)")
                    onOutcome?.invoke(true, "Image sent (${ClipboardImageTransfer.formatImageLabel(prepared.offer.mime, prepared.offer.sizeBytes)})")
                }
            }
        }
        return true
    }

    fun sendClipboard(text: String, onOutcome: ((Boolean, String) -> Unit)? = null) {
        val utf8Bytes = utf8ByteLength(text)
        if (utf8Bytes > MAX_CLIPBOARD_TEXT_BYTES.toLong()) {
            Log.w(TAG, "Rejected oversized clipboard send ($utf8Bytes bytes > $MAX_CLIPBOARD_TEXT_BYTES bytes)")
            onOutcome?.invoke(false, "Clipboard exceeds 1 MB limit")
            return
        }
        if (!isWithinWireLimit(text)) {
            Log.w(TAG, "Rejected clipboard send exceeding 1.25 MB wire limit after JSON encoding")
            onOutcome?.invoke(false, "Clipboard exceeds 1 MB limit")
            return
        }

        val hash = computeHash(text)
        lastSentEcho.record(hash)
        _lastSyncedImage.value = null
        _lastSyncedText.value = text
        _lastSyncTimestamp.value = System.currentTimeMillis()
        _lastSyncDirection.value = "phone"

        connectionManager.sendClipboard(text) { ok, msg ->
            if (ok) {
                Log.i(TAG, "Pushed clipboard to desktop ($utf8Bytes bytes)")
            } else {
                Log.w(TAG, "Failed to push clipboard: $msg")
            }
            onOutcome?.invoke(ok, msg)
        }
    }

    private fun isClipSensitive(desc: ClipDescription?): Boolean {
        if (desc == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (desc.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true) {
                return true
            }
        }
        val label = desc.label?.toString()?.lowercase() ?: ""
        return label.contains("password") || label.contains("credential") || label.contains("secret")
    }

    private fun computeHash(s: String): Long {
        var h = 1125899906842597L // prime
        val len = s.length
        for (i in 0 until len) {
            h = 31 * h + s[i].code
        }
        return h
    }
}

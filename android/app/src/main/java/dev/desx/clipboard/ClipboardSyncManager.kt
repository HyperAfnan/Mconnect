package dev.desx.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import dev.desx.connection.DeckConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Manages bidirectional clipboard synchronization between Android and Arch Linux.
 *
 * Enforces loop suppression, handles Android 10-16 clipboard security restrictions,
 * sensitive content filtering, and exposes reactive StateFlows for UI cards and Quick Settings.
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
        const val MAX_CLIPBOARD_TEXT_BYTES = 1_048_576 // 1 MiB UTF-8 payload limit
        const val MAX_WS_FRAME_BYTES = 1_310_720 // 1.25 MiB daemon incoming frame limit
        const val ECHO_SUPPRESSION_TTL_MS = 3_000L
        private const val CLIPBOARD_ENVELOPE_OVERHEAD_BYTES = 1024L

        /**
         * Tracks a single clipboard hash with a monotonic TTL so echoed updates are
         * dropped immediately while later legitimate re-copies still sync normally.
         */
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

    private val _isSyncEnabled = MutableStateFlow(prefs.getBoolean(KEY_SYNC_ENABLED, true))
    val isSyncEnabled: StateFlow<Boolean> = _isSyncEnabled.asStateFlow()

    private val _skipSensitive = MutableStateFlow(prefs.getBoolean(KEY_SKIP_SENSITIVE, true))
    val skipSensitive: StateFlow<Boolean> = _skipSensitive.asStateFlow()

    private val _lastSyncedText = MutableStateFlow<String?>(null)
    val lastSyncedText: StateFlow<String?> = _lastSyncedText.asStateFlow()

    private val _lastSyncTimestamp = MutableStateFlow(0L)
    val lastSyncTimestamp: StateFlow<Long> = _lastSyncTimestamp.asStateFlow()

    private val _lastSyncDirection = MutableStateFlow<String>("idle") // "desktop", "phone", "idle"
    val lastSyncDirection: StateFlow<String> = _lastSyncDirection.asStateFlow()

    // Echo suppression tracking with TTL cooldown
    private val lastReceivedEcho = EchoHashTracker(ECHO_SUPPRESSION_TTL_MS) { SystemClock.elapsedRealtime() }
    private val lastSentEcho = EchoHashTracker(ECHO_SUPPRESSION_TTL_MS) { SystemClock.elapsedRealtime() }

    // Foreground clipboard listener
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

    /**
     * Attaches system clipboard listener while Activity has user focus.
     */
    fun attachForegroundListener() {
        if (!isForegroundListenerAttached) {
            clipboardManager.addPrimaryClipChangedListener(primaryClipChangedListener)
            isForegroundListenerAttached = true
            Log.d(TAG, "Foreground clipboard listener attached")
        }
    }

    /**
     * Detaches clipboard listener when Activity leaves focus.
     */
    fun detachForegroundListener() {
        if (isForegroundListenerAttached) {
            clipboardManager.removePrimaryClipChangedListener(primaryClipChangedListener)
            isForegroundListenerAttached = false
            Log.d(TAG, "Foreground clipboard listener detached")
        }
    }

    /**
     * Handles incoming desktop clipboard event from the Linux daemon.
     */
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

    /**
     * Reads current primary clip from Android and sends to Linux desktop.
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

            val text = clip.getItemAt(0).coerceToText(context)?.toString()
            if (text.isNullOrEmpty()) {
                onOutcome?.invoke(false, "No text in clipboard")
                return false
            }

            val hash = computeHash(text)
            // Suppress echo on automated triggers if this was just received from desktop
            if (isAutoTrigger && lastReceivedEcho.isSuppressed(hash)) {
                Log.d(TAG, "Suppressed resending clip received from desktop")
                onOutcome?.invoke(true, "Already in sync")
                return true
            }

            sendClipboard(text, onOutcome)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Error reading clipboard: ${e.message}")
            onOutcome?.invoke(false, "Clipboard read error: ${e.message}")
            false
        }
    }

    /**
     * Sends raw text to the Linux desktop daemon over WebSocket.
     */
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

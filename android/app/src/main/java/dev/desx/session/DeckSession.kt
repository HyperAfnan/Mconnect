package dev.desx.session

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import dev.desx.connection.ConnectionStatus
import dev.desx.connection.DeckConnectionManager
import dev.desx.model.DeckLayoutManager
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import dev.desx.service.DeckService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow

/**
 * Application-scoped owner of the deck connection and audio stack.
 *
 * Outlives Activity recreation so rotation can no longer drop the WebSocket or
 * strand a live AudioRecord. The foreground service only anchors the process;
 * all state lives here.
 */
class DeckSession(context: Context) {

    private val appContext = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val pairingManager = PairingManager(appContext)
    val layoutManager = DeckLayoutManager(appContext)
    val connectionManager = DeckConnectionManager(appContext, pairingManager, scope)

    val isMicLive: StateFlow<Boolean> = connectionManager.isMicStreaming

    fun connect(deck: PairedDeck, isPairing: Boolean = false, pairingToken: String? = null) {
        connectionManager.connect(deck, isPairing, pairingToken)
        runCatching { DeckService.ensureStarted(appContext) }
            .onFailure { Log.w(TAG, "Foreground service start refused", it) }
    }

    fun disconnect() {
        connectionManager.disconnect()
        runCatching { DeckService.stop(appContext) }
    }

    /**
     * Called by [DeckService] only, after the foreground service has been promoted
     * to the microphone type. Capture must not begin before that promotion.
     */
    fun applyMicOn(): Boolean {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "Refusing to start mic: RECORD_AUDIO not granted")
            return false
        }
        if (connectionManager.status.value != ConnectionStatus.CONNECTED) {
            Log.w(TAG, "Refusing to start mic: deck not connected")
            return false
        }
        return connectionManager.startPhoneMic()
    }

    fun applyMicOff() {
        connectionManager.stopPhoneMic()
    }

    /** Privacy guard used by onTaskRemoved and service teardown. */
    fun forceStopMic() {
        if (connectionManager.phoneMicStreamer.isLive()) {
            connectionManager.stopPhoneMic()
        }
    }

    companion object {
        private const val TAG = "DeckSession"
    }
}

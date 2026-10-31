package dev.desx.session

import android.content.Context
import android.util.Log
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
     * to the microphone type. Capture does not begin until the daemon accepts the
     * start command (AUD-06).
     */
    fun startMic(onOutcome: (Boolean, String) -> Unit) {
        connectionManager.startPhoneMic(onOutcome)
    }

    fun applyMicOff() {
        connectionManager.stopPhoneMic()
    }

    fun reportMicError(message: String) {
        connectionManager.reportMicError(message)
    }

    /** Privacy guard used by onTaskRemoved and service teardown. */
    fun forceStopMic() {
        val daemonMicActive = connectionManager.discordState.value?.isMicActive == true
        if (connectionManager.phoneMicStreamer.isLive() || daemonMicActive) {
            connectionManager.stopPhoneMic()
        }
    }

    companion object {
        private const val TAG = "DeckSession"
    }
}

package dev.desx.session

import android.content.Context
import android.util.Log
import dev.desx.clipboard.ClipboardSyncManager
import dev.desx.connection.AutoConnectCoordinator
import dev.desx.connection.DeckConnectionManager
import dev.desx.discovery.DeckDiscoveryService
import dev.desx.discovery.NetworkConnectivityMonitor
import dev.desx.model.DeckLayoutManager
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import dev.desx.service.DeckService
import dev.desx.service.ReconnectWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow

/**
 * Application-scoped owner of the deck connection, discovery engine, and audio stack.
 *
 * Outlives Activity recreation so rotation or background transitions never drop
 * the WebSocket or strand a live AudioRecord. Coordinates auto-connection whenever
 * the phone and desktop are on the same local network (KDE Connect model).
 */
class DeckSession(context: Context) {

    private val appContext = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val pairingManager = PairingManager(appContext)
    val layoutManager = DeckLayoutManager(appContext)
    val connectionManager = DeckConnectionManager(appContext, pairingManager, scope)
    val discoveryService = DeckDiscoveryService(appContext, scope)
    val clipboardSyncManager = ClipboardSyncManager(appContext, connectionManager, scope)

    private val networkMonitor: NetworkConnectivityMonitor = NetworkConnectivityMonitor(
        appContext,
        onWifiAvailable = {
            Log.i(TAG, "Wi-Fi connected; scheduling discovery + direct reconnect")
            autoConnectCoordinator.onWifiAvailable()
        },
        onWifiLost = {
            autoConnectCoordinator.onWifiLost()
        }
    )

    val autoConnectCoordinator: AutoConnectCoordinator = AutoConnectCoordinator(
        pairingManager = pairingManager,
        connectionManager = connectionManager,
        discoveryService = discoveryService,
        networkMonitor = networkMonitor,
        onConnect = { deck -> connect(deck) },
        scope = scope
    )

    val isMicLive: StateFlow<Boolean> = connectionManager.isMicStreaming
    val isCameraLive: StateFlow<Boolean> = connectionManager.isCameraStreaming
    val isClipboardSyncLive: StateFlow<Boolean> = clipboardSyncManager.isSyncEnabled
    val lastErrorMessage: StateFlow<String?> = connectionManager.lastErrorMessage

    init {
        autoConnectCoordinator.start()
        connectionManager.onClipboardUpdateListener = { update ->
            clipboardSyncManager.onDesktopClipboardReceived(update.text, update.timestamp)
        }
    }

    fun connect(deck: PairedDeck, isPairing: Boolean = false, pairingToken: String? = null) {
        connectionManager.resetUserDisconnect()
        connectionManager.connect(deck, isPairing, pairingToken)
        if (!isPairing) {
            runCatching { ReconnectWorker.schedule(appContext) }
                .onFailure { Log.w(TAG, "Failed to schedule reconnect worker", it) }
        }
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

    fun forceStopCamera() {
        if (connectionManager.isCameraStreaming.value) {
            connectionManager.stopCamera()
        }
    }

    companion object {
        private const val TAG = "DeckSession"
    }
}

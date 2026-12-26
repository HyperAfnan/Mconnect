package dev.desx.session

import android.content.Context
import android.util.Log
import dev.desx.adb.AndroidDevSettingsGateway
import dev.desx.adb.SharedPrefsTempDevModeStore
import dev.desx.adb.TempDevModeController
import dev.desx.adb.WirelessAdbManager
import dev.desx.connection.ConnectionStatus
import dev.desx.clipboard.ClipboardSyncManager
import dev.desx.connection.AutoConnectCoordinator
import dev.desx.connection.DeckConnectionManager
import dev.desx.discovery.DeckDiscoveryService
import dev.desx.discovery.NetworkConnectivityMonitor
import dev.desx.model.DeckLayoutManager
import dev.desx.model.ScreenShareStartParams
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import dev.desx.screen.ScreenSharePrefs
import dev.desx.service.DeckService
import dev.desx.service.ReconnectWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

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
    val wirelessAdbManager = WirelessAdbManager(appContext)
    val tempDevModeController = TempDevModeController(
        gateway = AndroidDevSettingsGateway(wirelessAdbManager),
        store = SharedPrefsTempDevModeStore(appContext),
        scope = scope,
        disconnectDebounceMs = TempDevModeController.DEFAULT_DISCONNECT_DEBOUNCE_MS,
        onWirelessAdbDisabled = {
            if (connectionManager.status.value == ConnectionStatus.CONNECTED) {
                connectionManager.sendAdbWirelessReport(
                    enabled = false,
                    permissionGranted = wirelessAdbManager.hasWriteSecureSettings()
                )
            }
        }
    )
    val screenSharePrefs = ScreenSharePrefs(appContext)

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
        connectionManager.onClipboardImageOfferListener = { offer ->
            clipboardSyncManager.onDesktopImageOffer(offer)
        }
        connectionManager.onClipboardImageAbortListener = { abort ->
            clipboardSyncManager.onDesktopImageAbort(abort)
        }
        connectionManager.onClipboardImageChunkListener = { frame ->
            clipboardSyncManager.onDesktopImageChunk(frame)
        }
        connectionManager.onDisconnectCleanupListener = {
            clipboardSyncManager.onDisconnect()
        }
        connectionManager.onAdbWirelessSetEnabledListener = { enabled ->
            handleRemoteWirelessAdbToggle(enabled)
        }
        connectionManager.onMicSetEnabledListener = { enabled ->
            DeckService.setMic(appContext, enabled)
        }
        connectionManager.onCameraSetEnabledListener = { enabled ->
            DeckService.setCamera(appContext, enabled)
        }
        tempDevModeController.reconcileInitial(
            status = connectionManager.status.value,
            deferWhenDisconnected = true
        )
        scope.launch {
            connectionManager.status.collect { status ->
                tempDevModeController.onConnectionStatusChanged(
                    status = status,
                    isUserDisconnected = connectionManager.isUserDisconnected
                )
            }
        }
    }

    fun setTempDevModeEnabled(enabled: Boolean): Result<Unit> {
        return tempDevModeController.setEnabled(
            enabled = enabled,
            isCurrentlyConnected = connectionManager.status.value == ConnectionStatus.CONNECTED
        )
    }

    private suspend fun awaitWirelessDebuggingEnabled(
        minSettleMs: Long = 500L,
        timeoutMs: Long = 2000L
    ) {
        // Settings.Global writes flip synchronously in 1-4 ms, while AdbDebuggingManager
        // reacts asynchronously (~0.5-2 s later on Realme UI V16 and Samsung One UI 6.1).
        delay(minSettleMs)
        val deadline = System.currentTimeMillis() + (timeoutMs - minSettleMs).coerceAtLeast(0L)
        while (System.currentTimeMillis() < deadline) {
            if (wirelessAdbManager.isWirelessDebuggingEnabled()) return
            delay(200)
        }
    }

    private fun handleRemoteWirelessAdbToggle(enabled: Boolean) {
        scope.launch {
            if (!wirelessAdbManager.hasWriteSecureSettings()) {
                if (enabled) {
                    connectionManager.sendAdbWirelessReport(
                        enabled = false,
                        permissionGranted = false,
                        error = "Grant WRITE_SECURE_SETTINGS once via USB: ${WirelessAdbManager.GRANT_PERMISSION_COMMAND}"
                    )
                }
                return@launch
            }
            val result = wirelessAdbManager.setWirelessDebuggingEnabled(enabled)
            if (result.isSuccess) {
                if (enabled) {
                    delay(350)
                }
                connectionManager.sendAdbWirelessReport(
                    enabled = enabled,
                    permissionGranted = true
                )
            } else {
                connectionManager.sendAdbWirelessReport(
                    enabled = wirelessAdbManager.isWirelessDebuggingEnabled(),
                    permissionGranted = wirelessAdbManager.hasWriteSecureSettings(),
                    error = result.exceptionOrNull()?.message ?: "Failed to toggle Wireless Debugging"
                )
            }
        }
    }

    fun enableAndConnectWirelessAdb(onOutcome: (Boolean, String) -> Unit) {
        scope.launch {
            if (wirelessAdbManager.hasWriteSecureSettings()) {
                if (!wirelessAdbManager.isDeveloperOptionsEnabled()) {
                    wirelessAdbManager.setDeveloperOptionsEnabled(true)
                }
                val res = wirelessAdbManager.setWirelessDebuggingEnabled(true)
                if (res.isFailure) {
                    val msg = res.exceptionOrNull()?.message ?: "Failed to enable Wireless Debugging"
                    connectionManager.sendAdbWirelessReport(
                        enabled = wirelessAdbManager.isWirelessDebuggingEnabled(),
                        permissionGranted = wirelessAdbManager.hasWriteSecureSettings(),
                        error = msg
                    )
                    onOutcome(false, msg)
                    return@launch
                }
                awaitWirelessDebuggingEnabled()
            }
            connectionManager.sendAdbWirelessConnect(onOutcome)
        }
    }

    fun disconnectWirelessAdb(onOutcome: (Boolean, String) -> Unit) {
        connectionManager.sendAdbWirelessDisconnect { success, message ->
            if (wirelessAdbManager.hasWriteSecureSettings()) {
                wirelessAdbManager.setWirelessDebuggingEnabled(false)
            }
            onOutcome(success, message)
        }
    }

    fun pairWirelessAdb(pairingCode: String, onOutcome: (Boolean, String) -> Unit) {
        connectionManager.sendAdbWirelessPair(pairingCode, onOutcome)
    }

    fun startScreenShare(
        params: ScreenShareStartParams = screenSharePrefs.currentParams(),
        onOutcome: (Boolean, String) -> Unit
    ) {
        scope.launch {
            if (wirelessAdbManager.hasWriteSecureSettings() && !wirelessAdbManager.isWirelessDebuggingEnabled()) {
                if (!wirelessAdbManager.isDeveloperOptionsEnabled()) {
                    wirelessAdbManager.setDeveloperOptionsEnabled(true)
                }
                val res = wirelessAdbManager.setWirelessDebuggingEnabled(true)
                if (res.isSuccess) {
                    awaitWirelessDebuggingEnabled()
                }
            }
            connectionManager.startScreenShare(params, onOutcome)
        }
    }

    fun stopScreenShare(onOutcome: (Boolean, String) -> Unit) {
        connectionManager.stopScreenShare(onOutcome)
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
        tempDevModeController.onUserDisconnect()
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

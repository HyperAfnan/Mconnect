package dev.desx.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import dev.desx.R
import dev.desx.adb.AndroidDevSettingsGateway
import dev.desx.adb.SharedPrefsTempDevModeStore
import dev.desx.adb.TempDevFeatures
import dev.desx.adb.TempDevModeController
import dev.desx.adb.WirelessAdbManager
import dev.desx.connection.ConnectionStatus
import dev.desx.clipboard.ClipboardSyncManager
import dev.desx.connection.AutoConnectCoordinator
import dev.desx.connection.DeckConnectionManager
import dev.desx.connection.ScreenShareAdbPolicy
import dev.desx.discovery.DeckDiscoveryService
import dev.desx.discovery.NetworkConnectivityMonitor
import dev.desx.model.DeckLayoutManager
import dev.desx.model.ScreenShareStartParams
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import dev.desx.screen.ScreenSharePrefs
import dev.desx.service.DeckService
import dev.desx.service.ReconnectWorker
import dev.desx.ui.theme.ThemePrefs
import dev.desx.update.ApkDownloader
import dev.desx.update.GitHubUpdateApi
import dev.desx.update.UpdateManager
import dev.desx.update.UpdatePreferences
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private var screenShareFeatureWasActive = false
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
    val themePrefs = ThemePrefs(appContext)

    private val updateUserAgent: String = runCatching {
        @Suppress("DEPRECATION")
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
    }.getOrNull()?.takeIf { it.isNotBlank() }
        ?.let { "MConnect-Android/$it" }
        ?: "MConnect-Android"

    val updateManager = UpdateManager(
        context = appContext,
        scope = scope,
        api = GitHubUpdateApi(updateUserAgent),
        preferences = UpdatePreferences(appContext),
        downloader = ApkDownloader(
            baseDir = java.io.File(appContext.cacheDir, "updates"),
            client = GitHubUpdateApi.buildUpdateHttpClient(callTimeoutSeconds = 0L),
            userAgent = updateUserAgent
        )
    )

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
        // A share can also be stopped from the desktop/CLI; release the feature-scoped Android
        // debugging settings whenever an active share transitions to inactive, not only when the
        // phone initiated the stop.
        scope.launch {
            connectionManager.screenShareState.collect { state ->
                if (state.active) {
                    screenShareFeatureWasActive = true
                } else if (screenShareFeatureWasActive) {
                    screenShareFeatureWasActive = false
                    tempDevModeController.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
                }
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

    /** User-facing disclosure shown when a feature enables Android debugging prerequisites. */
    private fun showDisclosure(message: String) {
        mainHandler.post {
            runCatching { Toast.makeText(appContext, message, Toast.LENGTH_LONG).show() }
                .onFailure { Log.w(TAG, "Failed to show disclosure toast", it) }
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
            val result = tempDevModeController.setWirelessDebuggingExplicit(enabled)
            if (result.isSuccess) {
                if (!enabled) {
                    // Remote teardown: restore Developer Options if the wireless-ADB feature enabled them.
                    tempDevModeController.releaseFeatureDevMode(TempDevFeatures.WIRELESS_ADB)
                }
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

    /**
     * Explicit user request for Wireless ADB ("Enable & Connect" on ControlScreen / tile /
     * widget). Enabling Developer Options + Wireless Debugging is expected for this action, so
     * it is disclosed (toast) and routed through [TempDevModeController] which remembers the
     * prior state; [disconnectWirelessAdb], explicit disconnect and remote disable restore only
     * what this feature turned on.
     */
    fun enableAndConnectWirelessAdb(onOutcome: (Boolean, String) -> Unit) {
        scope.launch {
            if (connectionManager.status.value != ConnectionStatus.CONNECTED) {
                onOutcome(false, "Not connected to desktop")
                return@launch
            }
            if (wirelessAdbManager.hasWriteSecureSettings()) {
                val needsPrerequisites = !wirelessAdbManager.isDeveloperOptionsEnabled() ||
                    !wirelessAdbManager.isWirelessDebuggingEnabled()
                if (needsPrerequisites) {
                    showDisclosure(appContext.getString(R.string.wireless_adb_disclosure))
                }
                val res = tempDevModeController.ensureFeatureDevMode(TempDevFeatures.WIRELESS_ADB)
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
            // Explicit teardown: release the feature-scoped restore record (restores Developer
            // Options only if this feature enabled them) and turn Wireless Debugging off.
            tempDevModeController.releaseFeatureDevMode(TempDevFeatures.WIRELESS_ADB)
            tempDevModeController.setWirelessDebuggingExplicit(false)
            onOutcome(success, message)
        }
    }

    fun pairWirelessAdb(pairingCode: String, onOutcome: (Boolean, String) -> Unit) {
        connectionManager.sendAdbWirelessPair(pairingCode, onOutcome)
    }

    /**
     * True when starting screen share would need to flip Android Wireless Debugging on
     * (ACONN-04 / AFEAT-01 / AUI-03). Callers with a UI surface must ask the user first.
     */
    fun screenShareRequiresWirelessDebugging(): Boolean =
        ScreenShareAdbPolicy.requiresConfirmation(
            hasWriteSecureSettings = wirelessAdbManager.hasWriteSecureSettings(),
            isWirelessDebuggingEnabled = wirelessAdbManager.isWirelessDebuggingEnabled()
        )

    fun screenShareConfirmationMessage(): String =
        appContext.getString(R.string.screen_share_needs_confirmation)

    /**
     * Starts screen share from surfaces without a confirmation dialog (Quick Settings tile,
     * home-screen widget). Never mutates Android settings: when Wireless Debugging is off it
     * fails with a message asking the user to confirm in the app.
     */
    fun startScreenShare(
        params: ScreenShareStartParams = screenSharePrefs.currentParams(),
        onOutcome: (Boolean, String) -> Unit
    ) {
        if (screenShareRequiresWirelessDebugging()) {
            onOutcome(false, screenShareConfirmationMessage())
            return
        }
        connectionManager.startScreenShare(params, onOutcome)
    }

    /**
     * Starts screen share after the user explicitly confirmed enabling Android Developer
     * Options + Wireless Debugging (ControlScreen confirmation dialog). Enablement goes through
     * [TempDevModeController] so the prior state is persisted and only what this feature turned
     * on is restored on [stopScreenShare], explicit disconnect or controller disable.
     */
    fun startScreenShareConfirmed(
        params: ScreenShareStartParams = screenSharePrefs.currentParams(),
        onOutcome: (Boolean, String) -> Unit
    ) {
        scope.launch {
            if (connectionManager.status.value != ConnectionStatus.CONNECTED) {
                onOutcome(false, "Not connected to desktop")
                return@launch
            }
            if (!screenShareRequiresWirelessDebugging()) {
                connectionManager.startScreenShare(params, onOutcome)
                return@launch
            }
            val createdRecord = !tempDevModeController.hasActiveFeatureRecord(TempDevFeatures.SCREEN_SHARE)
            val result = tempDevModeController.ensureFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
            if (result.isFailure) {
                onOutcome(false, result.exceptionOrNull()?.message ?: "Failed to enable Wireless Debugging")
                return@launch
            }
            awaitWirelessDebuggingEnabled()
            connectionManager.startScreenShare(params) { ok, message ->
                if (!ok && createdRecord) {
                    // The share never started: undo the prerequisite enablement from this call.
                    tempDevModeController.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
                }
                onOutcome(ok, message)
            }
        }
    }

    fun stopScreenShare(onOutcome: (Boolean, String) -> Unit) {
        connectionManager.stopScreenShare { ok, message ->
            if (ok) {
                // Sharing stopped: restore only the Android settings this feature turned on.
                tempDevModeController.releaseFeatureDevMode(TempDevFeatures.SCREEN_SHARE)
            }
            onOutcome(ok, message)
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

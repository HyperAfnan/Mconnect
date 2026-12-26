package dev.desx

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.desx.audio.MicSourceMode
import dev.desx.connection.ConnectionStatus
import dev.desx.connection.DeckConnectionManager
import dev.desx.discovery.DeckDiscoveryService
import dev.desx.model.DeckLayoutManager
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import dev.desx.service.DeckService
import dev.desx.session.DeckSession
import dev.desx.ui.DeckScreen
import dev.desx.ui.DiscoveryScreen
import dev.desx.ui.PairingScreen
import dev.desx.notifications.DeckNotificationListenerService
import dev.desx.notifications.NotificationFilterManager
import dev.desx.ui.sheets.NotificationFilterSheet
import dev.desx.ui.theme.DeckDarkBg
import dev.desx.ui.theme.DesxTheme
import dev.desx.widget.DeckActionsWidgetProvider

enum class ScreenState {
    DISCOVERY,
    PAIRING,
    CONTROL_DECK
}

class MainActivity : ComponentActivity() {

    private lateinit var session: DeckSession
    private lateinit var discoveryService: DeckDiscoveryService
    private lateinit var pairingManager: PairingManager
    private lateinit var connectionManager: DeckConnectionManager
    private lateinit var layoutManager: DeckLayoutManager
    private var isBatteryOptimizationExempt by mutableStateOf(true)
    private var pendingWidgetAction by mutableStateOf<String?>(null)

    private fun captureWidgetAction(incoming: Intent?) {
        val action = incoming?.getStringExtra(DeckActionsWidgetProvider.EXTRA_WIDGET_ACTION) ?: return
        incoming.removeExtra(DeckActionsWidgetProvider.EXTRA_WIDGET_ACTION)
        pendingWidgetAction = action
    }

    private fun checkBatteryOptimizationExempt(): Boolean {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return powerManager.isIgnoringBatteryOptimizations(packageName)
    }

    @SuppressLint("BatteryLife")
    private fun requestDisableBatteryOptimization() {
        val directIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { startActivity(directIntent) }
            .onFailure {
                runCatching { startActivity(fallbackIntent) }
                    .onFailure {
                        Toast.makeText(this, "Open Battery Settings to allow background activity", Toast.LENGTH_LONG).show()
                    }
            }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        isBatteryOptimizationExempt = checkBatteryOptimizationExempt()

        session = (application as DesxApp).session
        discoveryService = session.discoveryService
        pairingManager = session.pairingManager
        connectionManager = session.connectionManager
        layoutManager = session.layoutManager
        captureWidgetAction(intent)

        setContent {
            CompositionLocalProvider(
                androidx.lifecycle.compose.LocalLifecycleOwner provides this,
                androidx.compose.ui.platform.LocalLifecycleOwner provides this
            ) {
                DesxTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = DeckDarkBg
                    ) {
                    val isPairingStoreLoaded by pairingManager.isLoaded.collectAsStateWithLifecycle()
                    val initialScreen = if (pairingManager.getPairedDecks().isNotEmpty()) ScreenState.CONTROL_DECK else ScreenState.DISCOVERY
                    var currentScreen by rememberSaveable { mutableStateOf(initialScreen) }
                    val decks by discoveryService.discoveredDecks.collectAsStateWithLifecycle()
                    val pairedDaemonIds by pairingManager.pairedDaemonIds.collectAsStateWithLifecycle()
                    val isSearching by discoveryService.isSearching.collectAsStateWithLifecycle()
                    val connectionStatus by connectionManager.status.collectAsStateWithLifecycle()
                    val connectedHost by connectionManager.connectedHost.collectAsStateWithLifecycle()
                    val liveMetrics by connectionManager.liveMetrics.collectAsStateWithLifecycle()
                    val obsState by connectionManager.obsState.collectAsStateWithLifecycle()
                    val discordState by connectionManager.discordState.collectAsStateWithLifecycle()
                    val syncedChunksCount by connectionManager.syncedChunksCount.collectAsStateWithLifecycle()
                    val lastSavedRecording by connectionManager.lastSavedRecording.collectAsStateWithLifecycle()
                    val micLevel by connectionManager.micLevel.collectAsStateWithLifecycle()
                    val micGain by connectionManager.micGain.collectAsStateWithLifecycle()
                    val micSourceMode by connectionManager.micSourceMode.collectAsStateWithLifecycle()
                    val isNoiseSuppressionEnabled by connectionManager.isNoiseSuppressionEnabled.collectAsStateWithLifecycle()
                    val isEchoCancellationEnabled by connectionManager.isEchoCancellationEnabled.collectAsStateWithLifecycle()
                    val isNoiseGateEnabled by connectionManager.isNoiseGateEnabled.collectAsStateWithLifecycle()
                    val audioRoutingState by connectionManager.audioRoutingState.collectAsStateWithLifecycle()
                    val audioBridgeState by connectionManager.audioBridgeState.collectAsStateWithLifecycle()
                    val isProjectionActive by connectionManager.isProjectionActive.collectAsStateWithLifecycle()
                    val micError by connectionManager.micError.collectAsStateWithLifecycle()
                    val cameraState by connectionManager.cameraState.collectAsStateWithLifecycle()
                    val isCameraStreaming by connectionManager.isCameraStreaming.collectAsStateWithLifecycle()
                    val isCameraTorchEnabled by connectionManager.isCameraTorchEnabled.collectAsStateWithLifecycle()
                    val cameraLensFacing by connectionManager.cameraLensFacing.collectAsStateWithLifecycle()
                    val cameraZoomRatio by connectionManager.cameraZoomRatio.collectAsStateWithLifecycle()
                    val cameraError by connectionManager.cameraError.collectAsStateWithLifecycle()
                    val tiles by remember { mutableStateOf(layoutManager.getTiles()) }
                    val filterManager = remember { NotificationFilterManager.getInstance(this@MainActivity) }
                    val isNotifMasterEnabled by filterManager.masterEnabled.collectAsStateWithLifecycle()
                    val blockedPackages by filterManager.blockedPackages.collectAsStateWithLifecycle()
                    val isClipboardSyncEnabled by session.clipboardSyncManager.isSyncEnabled.collectAsStateWithLifecycle()
                    val lastSyncedClipboardText by session.clipboardSyncManager.lastSyncedText.collectAsStateWithLifecycle()
                    val lastSyncedClipboardTimestamp by session.clipboardSyncManager.lastSyncTimestamp.collectAsStateWithLifecycle()
                    val lastSyncedClipboardDirection by session.clipboardSyncManager.lastSyncDirection.collectAsStateWithLifecycle()
                    val adbWirelessState by connectionManager.adbWirelessState.collectAsStateWithLifecycle()
                    val screenShareState by connectionManager.screenShareState.collectAsStateWithLifecycle()
                    val screenShareParams by session.screenSharePrefs.params.collectAsStateWithLifecycle()
                    val hasAdbPermission by session.wirelessAdbManager.hasPermission.collectAsStateWithLifecycle()
                    val isAdbEnabledOnDevice by session.wirelessAdbManager.isEnabledOnDevice.collectAsStateWithLifecycle()
                    val lastErrorMessage by session.lastErrorMessage.collectAsStateWithLifecycle()
                    var isNotifAccessGranted by remember {
                        mutableStateOf(DeckNotificationListenerService.isNotificationAccessGranted(this@MainActivity))
                    }
                    var showNotifFilterSheet by rememberSaveable { mutableStateOf(false) }

                    // Scope FLAG_KEEP_SCREEN_ON strictly to active camera streaming/blackout states
                    LaunchedEffect(isCameraStreaming) {
                        if (isCameraStreaming) {
                            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }

                    LaunchedEffect(micError) {
                        micError?.let { message ->
                            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                            connectionManager.clearMicError()
                        }
                    }

                    LaunchedEffect(cameraError) {
                        cameraError?.let { message ->
                            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                        }
                    }

                    val cameraPermissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission()
                    ) { isGranted ->
                        if (isGranted) {
                            connectionManager.startCamera(this@MainActivity)
                        } else {
                            Toast.makeText(this@MainActivity, "Camera permission required for Virtual Camera", Toast.LENGTH_SHORT).show()
                        }
                    }

                    val recordAudioLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission()
                    ) { isGranted ->
                        if (isGranted) {
                            DeckService.setMic(this@MainActivity, true)
                        } else {
                            Toast.makeText(this@MainActivity, "Microphone permission required for Phone Mic", Toast.LENGTH_SHORT).show()
                        }
                    }

                    val mediaProjectionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.StartActivityForResult()
                    ) { result ->
                        val data = result.data
                        if (result.resultCode == Activity.RESULT_OK && data != null) {
                            DeckService.grantProjection(this@MainActivity, result.resultCode, data)
                        } else {
                            Toast.makeText(this@MainActivity, "Audio capture permission denied", Toast.LENGTH_SHORT).show()
                        }
                    }

                    LaunchedEffect(pendingWidgetAction) {
                        val action = pendingWidgetAction ?: return@LaunchedEffect
                        pendingWidgetAction = null
                        if (connectionManager.status.value != ConnectionStatus.CONNECTED) {
                            Toast.makeText(this@MainActivity, "Connecting to desktop…", Toast.LENGTH_SHORT).show()
                            session.autoConnectCoordinator.attemptDirectReconnect(graceDelayMs = 0L)
                            return@LaunchedEffect
                        }
                        when (action) {
                            DeckActionsWidgetProvider.ACTIVITY_ACTION_MIC_ON -> {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                    DeckService.setMic(this@MainActivity, true)
                                } else {
                                    recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                            DeckActionsWidgetProvider.ACTIVITY_ACTION_CAMERA_ON -> {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                    connectionManager.startCamera(this@MainActivity)
                                } else {
                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                }
                            }
                        }
                    }

                    val notificationPermissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission()
                    ) { }

                    val requestNotificationPermissionIfNeeded = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.POST_NOTIFICATIONS
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }

                    LaunchedEffect(Unit) {
                        val prefs = getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                        val savedGain = prefs.getFloat("mic_gain", 1.5f)
                        val savedMode = prefs.getString("mic_mode", MicSourceMode.MIC.name) ?: MicSourceMode.MIC.name
                        val savedNS = prefs.getBoolean("mic_ns", true)
                        val savedAEC = prefs.getBoolean("mic_aec", true)
                        val savedGate = prefs.getBoolean("mic_gate", true)

                        connectionManager.setMicGain(savedGain)
                        try {
                            connectionManager.setMicSourceMode(MicSourceMode.valueOf(savedMode))
                        } catch (_: Exception) {}
                        connectionManager.setNoiseSuppression(savedNS)
                        connectionManager.setEchoCancellation(savedAEC)
                        connectionManager.setNoiseGate(savedGate)

                        val loadedPairingState = pairingManager.awaitLoaded()
                        val paired = loadedPairingState.pairedDecks.firstOrNull()
                        if (paired != null) {
                            if (currentScreen == ScreenState.DISCOVERY) {
                                currentScreen = ScreenState.CONTROL_DECK
                            }
                            if (connectionStatus == ConnectionStatus.DISCONNECTED) {
                                requestNotificationPermissionIfNeeded()
                                session.connect(paired)
                            }
                        }
                    }

                    LaunchedEffect(connectionStatus) {
                        when (connectionStatus) {
                            ConnectionStatus.CONNECTED -> {
                                currentScreen = ScreenState.CONTROL_DECK
                            }
                            ConnectionStatus.AUTH_FAILED -> {
                                if (currentScreen != ScreenState.PAIRING) {
                                    Toast.makeText(this@MainActivity, "Authentication failed. Re-pair device.", Toast.LENGTH_LONG).show()
                                    currentScreen = ScreenState.DISCOVERY
                                }
                            }
                            ConnectionStatus.DISCONNECTED -> {
                                if (currentScreen != ScreenState.PAIRING && (connectionManager.isUserDisconnected || (isPairingStoreLoaded && pairingManager.getPairedDecks().isEmpty()))) {
                                    currentScreen = ScreenState.DISCOVERY
                                }
                            }
                            else -> {}
                        }
                    }

                    when (currentScreen) {
                        ScreenState.DISCOVERY -> {
                            DiscoveryScreen(
                                decks = decks,
                                pairedDaemonIds = pairedDaemonIds,
                                isSearching = isSearching,
                                onRefresh = {
                                    discoveryService.stopDiscovery()
                                    discoveryService.startDiscovery()
                                },
                                onOpenQrScanner = {
                                    currentScreen = ScreenState.PAIRING
                                },
                                onConnectToDeck = { deck ->
                                    val paired = pairingManager.getPairedDecks().find { it.daemonId == deck.daemonId }
                                    if (paired != null) {
                                        val updated = paired.copy(lastKnownEndpoint = deck.endpoint)
                                        pairingManager.updatePairedDeck(updated)
                                        requestNotificationPermissionIfNeeded()
                                        session.connect(updated)
                                        currentScreen = ScreenState.CONTROL_DECK
                                    } else {
                                        currentScreen = ScreenState.PAIRING
                                    }
                                }
                            )
                        }

                        ScreenState.PAIRING -> {
                            PairingScreen(
                                connectionStatus = connectionStatus,
                                lastErrorMessage = lastErrorMessage,
                                onBack = {
                                    connectionManager.disconnect()
                                    currentScreen = ScreenState.DISCOVERY
                                },
                                onCancelPairing = {
                                    connectionManager.disconnect()
                                },
                                onPairSuccess = { payload ->
                                    val pairedDeck = PairedDeck(
                                        daemonId = payload.daemonId,
                                        deviceName = payload.deviceName,
                                        lastKnownEndpoint = payload.endpoint,
                                        authToken = payload.pairingToken,
                                        certFingerprintSha256 = payload.certFingerprintSha256
                                    )
                                    session.connect(
                                        deck = pairedDeck,
                                        isPairing = true,
                                        pairingToken = payload.pairingToken
                                    )
                                }
                            )
                        }

                        ScreenState.CONTROL_DECK -> {
                            DeckScreen(
                                connectedHost = connectedHost,
                                connectionStatus = connectionStatus,
                                liveMetrics = liveMetrics,
                                obsState = obsState,
                                tiles = tiles,
                                onTriggerAction = { action, callback ->
                                    connectionManager.sendCommand(action) { result ->
                                        callback(result.success, result.message)
                                    }
                                },
                                onKillProcess = { pid, callback ->
                                    connectionManager.killProcess(pid) { result ->
                                        callback(result.success, result.message)
                                    }
                                },
                                onSetObsScene = { scene, callback ->
                                    connectionManager.setObsScene(scene) { result ->
                                        callback(result.success, result.message)
                                    }
                                },
                                onToggleObsRecord = { callback ->
                                    connectionManager.toggleObsRecord { result ->
                                        callback(result.success, result.message)
                                    }
                                },
                                onToggleObsVirtualCam = { callback ->
                                    connectionManager.toggleObsVirtualCam { result ->
                                        callback(result.success, result.message)
                                    }
                                },
                                onToggleObsWindow = { callback ->
                                    connectionManager.toggleObsWindow { result ->
                                        callback(result.success, result.message)
                                    }
                                },
                                onToggleObsSource = { scene, itemId, enabled, callback ->
                                    connectionManager.toggleObsSource(scene, itemId, enabled) { result ->
                                        callback(result.success, result.message)
                                    }
                                },
                                discordState = discordState,
                                syncedChunksCount = syncedChunksCount,
                                lastSavedRecording = lastSavedRecording,
                                micLevel = micLevel,
                                micGain = micGain,
                                onSetMicGain = { newGain ->
                                    connectionManager.setMicGain(newGain)
                                    val prefs = getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                                    prefs.edit().putFloat("mic_gain", newGain).apply()
                                },
                                micSourceMode = micSourceMode,
                                onSetMicSourceMode = { newMode ->
                                    connectionManager.setMicSourceMode(newMode)
                                    val prefs = getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                                    prefs.edit().putString("mic_mode", newMode.name).apply()
                                },
                                isNoiseSuppressionEnabled = isNoiseSuppressionEnabled,
                                onSetNoiseSuppression = { enabled ->
                                    connectionManager.setNoiseSuppression(enabled)
                                    val prefs = getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                                    prefs.edit().putBoolean("mic_ns", enabled).apply()
                                },
                                isEchoCancellationEnabled = isEchoCancellationEnabled,
                                onSetEchoCancellation = { enabled ->
                                    connectionManager.setEchoCancellation(enabled)
                                    val prefs = getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                                    prefs.edit().putBoolean("mic_aec", enabled).apply()
                                },
                                isNoiseGateEnabled = isNoiseGateEnabled,
                                onSetNoiseGate = { enabled ->
                                    connectionManager.setNoiseGate(enabled)
                                    val prefs = getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                                    prefs.edit().putBoolean("mic_gate", enabled).apply()
                                },
                                onToggleDiscordRecord = { callback ->
                                    connectionManager.toggleDiscordRecord { result ->
                                        callback(result.success, result.message)
                                    }
                                },
                                onToggleDiscordMic = { callback ->
                                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                        val turningOn = !session.isMicLive.value
                                        DeckService.setMic(this@MainActivity, turningOn)
                                        callback(true, if (turningOn) "Starting microphone…" else "Microphone off")
                                    } else {
                                        recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                audioRoutingState = audioRoutingState,
                                onToggleAutoAudioRoute = {
                                    connectionManager.toggleAutoAudioRouting()
                                },
                                onRouteAudioNow = {
                                    connectionManager.routeToBluetoothNow()
                                },
                                audioBridgeState = audioBridgeState,
                                isProjectionActive = isProjectionActive,
                                onSelectBridgeDirection = { dir ->
                                    if (dir == "off") {
                                        connectionManager.stopAudioBridge()
                                    } else {
                                        connectionManager.startAudioBridge(dir)
                                    }
                                },
                                onToggleAutoBridge = { enabled ->
                                    connectionManager.setAudioBridgeMode(autoEnabled = enabled)
                                },
                                onToggleMutePcSpeakers = { mute ->
                                    connectionManager.setAudioBridgeMode(
                                        autoEnabled = audioBridgeState.autoEnabled,
                                        mutePcSpeakers = mute
                                    )
                                },
                                onRequestProjectionPermission = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                        mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
                                    } else {
                                        Toast.makeText(this@MainActivity, "Phone → PC audio requires Android 10+", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                cameraState = cameraState,
                                isCameraStreaming = isCameraStreaming,
                                isCameraTorchEnabled = isCameraTorchEnabled,
                                cameraLensFacing = cameraLensFacing,
                                cameraZoomRatio = cameraZoomRatio,
                                cameraError = cameraError,
                                onToggleCamera = {
                                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                        connectionManager.toggleCamera(this@MainActivity)
                                    } else {
                                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                    }
                                },
                                onToggleCameraTorch = { connectionManager.toggleCameraTorch() },
                                onSwitchCameraLens = { connectionManager.switchCameraLens(this@MainActivity) },
                                onSetCameraZoom = { zoom -> connectionManager.setCameraZoom(zoom) },
                                onClearCameraError = { connectionManager.clearCameraError() },
                                isNotificationSyncEnabled = isNotifMasterEnabled,
                                isNotificationPermissionGranted = isNotifAccessGranted,
                                blockedNotificationsCount = blockedPackages.size,
                                onToggleNotificationSync = { filterManager.setMasterEnabled(it) },
                                onOpenNotificationFilterSheet = { showNotifFilterSheet = true },
                                isClipboardSyncEnabled = isClipboardSyncEnabled,
                                lastSyncedClipboardText = lastSyncedClipboardText,
                                lastSyncedClipboardTimestamp = lastSyncedClipboardTimestamp,
                                lastSyncedClipboardDirection = lastSyncedClipboardDirection,
                                onToggleClipboardSync = { session.clipboardSyncManager.toggleSync() },
                                onPushClipboard = { session.clipboardSyncManager.readAndSendCurrentClipboard() },
                                onPullClipboard = { connectionManager.queryDesktopClipboard { _, _ -> } },
                                isBatteryOptimizationExempt = isBatteryOptimizationExempt,
                                onDisableBatteryOptimization = { requestDisableBatteryOptimization() },
                                adbWirelessState = adbWirelessState,
                                screenShareState = screenShareState,
                                screenShareParams = screenShareParams,
                                hasAdbPermission = hasAdbPermission,
                                isAdbEnabledOnDevice = isAdbEnabledOnDevice,
                                onConnectWirelessAdb = {
                                    session.enableAndConnectWirelessAdb { success, message ->
                                        runOnUiThread {
                                            if (!success && message.isNotBlank()) {
                                                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },
                                onDisconnectWirelessAdb = {
                                    session.disconnectWirelessAdb { success, message ->
                                        runOnUiThread {
                                            if (!success && message.isNotBlank()) {
                                                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },
                                onPairWirelessAdb = { code ->
                                    session.pairWirelessAdb(code) { success, message ->
                                        runOnUiThread {
                                            Toast.makeText(
                                                this@MainActivity,
                                                if (success) message else message.ifBlank { "Pairing failed" },
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                },
                                onStartScreenShare = {
                                    session.startScreenShare(screenShareParams) { success, message ->
                                        runOnUiThread {
                                            if (!success && message.isNotBlank()) {
                                                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },
                                onStopScreenShare = {
                                    session.stopScreenShare { success, message ->
                                        runOnUiThread {
                                            if (!success && message.isNotBlank()) {
                                                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                },
                                onSelectScreenPreset = { preset -> session.screenSharePrefs.selectPreset(preset) },
                                onUpdateScreenFlags = { audio, stayAwake, turnScreenOff, viewOnly, newDisplay ->
                                    session.screenSharePrefs.updateFlags(
                                        audio = audio,
                                        stayAwake = stayAwake,
                                        turnScreenOff = turnScreenOff,
                                        viewOnly = viewOnly,
                                        newDisplay = newDisplay
                                    )
                                },
                                onOpenDeveloperOptions = { session.wirelessAdbManager.openDeveloperOptions() },
                                onDisconnect = {
                                    session.disconnect()
                                    currentScreen = ScreenState.DISCOVERY
                                }
                            )

                            if (showNotifFilterSheet) {
                                NotificationFilterSheet(
                                    filterManager = filterManager,
                                    onDismiss = {
                                        showNotifFilterSheet = false
                                        isNotifAccessGranted = DeckNotificationListenerService.isNotificationAccessGranted(this@MainActivity)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureWidgetAction(intent)
    }

    override fun onStart() {
        super.onStart()
        discoveryService.startDiscovery()
        discoveryService.triggerDiscoveryBurst()
    }

    override fun onResume() {
        super.onResume()
        isBatteryOptimizationExempt = checkBatteryOptimizationExempt()
        if (::session.isInitialized) {
            session.clipboardSyncManager.attachForegroundListener()
            session.wirelessAdbManager.refreshState()
            if (connectionManager.status.value == ConnectionStatus.CONNECTED) {
                connectionManager.queryAdbWirelessState()
                connectionManager.queryScreenShareState()
            }
        }
    }

    override fun onPause() {
        if (::session.isInitialized) {
            session.clipboardSyncManager.detachForegroundListener()
        }
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // Discovery is application-scoped under DeckSession so background reconnections continue
    }

    override fun onDestroy() {
        super.onDestroy()
        // The deck session is application-scoped on purpose: Activity recreation
        // (rotation, theme change) must not drop the socket or the microphone.
    }
}

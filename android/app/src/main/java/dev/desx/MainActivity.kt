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
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.desx.audio.MicSourceMode
import dev.desx.connection.ConnectionStatus
import dev.desx.connection.DeckConnectionManager
import dev.desx.connection.LaunchPolicy
import dev.desx.connection.PairingExitPolicy
import dev.desx.connection.ScreenShareAdbPolicy
import dev.desx.discovery.DeckDiscoveryService
import dev.desx.notifications.NotificationFilterManager
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import dev.desx.service.DeckService
import dev.desx.session.DeckSession
import dev.desx.ui.AboutScreen
import dev.desx.ui.AppNotificationsScreen
import dev.desx.ui.CameraBlackoutOverlay
import dev.desx.ui.ControlScreen
import dev.desx.ui.HomeScreen
import dev.desx.ui.PairingScreen
import dev.desx.ui.RequestFeatureScreen
import dev.desx.ui.SettingsScreen
import dev.desx.ui.UpdatesScreen
import dev.desx.ui.components.MConnectDrawerContent
import dev.desx.ui.notifications.InstalledAppsLoader
import dev.desx.ui.notifications.NotificationAppEntry
import dev.desx.ui.theme.DesxTheme
import dev.desx.update.UpdateInstaller
import dev.desx.update.UpdateNotifier
import dev.desx.widget.DeckActionsWidgetProvider
import kotlinx.coroutines.launch
import java.io.File

enum class AppScreen {
    HOME,
    CONTROL,
    SCAN,
    SETTINGS,
    APP_NOTIFICATIONS,
    UPDATES,
    ABOUT,
    REQUEST_FEATURE
}

class MainActivity : ComponentActivity() {

    private lateinit var session: DeckSession
    private lateinit var discoveryService: DeckDiscoveryService
    private lateinit var pairingManager: PairingManager
    private lateinit var connectionManager: DeckConnectionManager
    private var isBatteryOptimizationExempt by mutableStateOf(true)
    private var pendingWidgetAction by mutableStateOf<String?>(null)
    private var pendingOpenUpdates by mutableStateOf(false)
    private var pendingInstallUpdate by mutableStateOf(false)
    private var lastInstallLaunchPath: String? = null
    private var lastInstallLaunchAtMs: Long = 0L
    private var pendingInstallApkPath: String? = null

    private fun captureWidgetAction(incoming: Intent?) {
        val action = incoming?.getStringExtra(DeckActionsWidgetProvider.EXTRA_WIDGET_ACTION) ?: return
        incoming.removeExtra(DeckActionsWidgetProvider.EXTRA_WIDGET_ACTION)
        pendingWidgetAction = action
    }

    private fun captureUpdateIntent(incoming: Intent?) {
        if (incoming == null) return
        if (incoming.getBooleanExtra(UpdateNotifier.EXTRA_OPEN_UPDATES, false)) {
            incoming.removeExtra(UpdateNotifier.EXTRA_OPEN_UPDATES)
            pendingOpenUpdates = true
        }
        if (incoming.getBooleanExtra(UpdateNotifier.EXTRA_INSTALL_UPDATE, false)) {
            incoming.removeExtra(UpdateNotifier.EXTRA_INSTALL_UPDATE)
            pendingInstallUpdate = true
        }
    }

    private fun openAppNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        runCatching { startActivity(intent) }
            .onFailure {
                runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
                    .onFailure {
                        Toast.makeText(this, "Open Android notification settings for MConnect", Toast.LENGTH_LONG).show()
                    }
            }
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
        captureWidgetAction(intent)
        captureUpdateIntent(intent)

        val appVersionLabel = runCatching {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "0.1.0"

        setContent {
            CompositionLocalProvider(
                androidx.lifecycle.compose.LocalLifecycleOwner provides this,
                androidx.compose.ui.platform.LocalLifecycleOwner provides this
            ) {
                val themeState by session.themePrefs.state.collectAsStateWithLifecycle()
                DesxTheme(
                    colorPreset = themeState.preset,
                    dynamicColor = themeState.useWallpaperColors
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        val pairingStoreState by pairingManager.storeState.collectAsStateWithLifecycle()
                        val isPairingStoreLoaded by pairingManager.isLoaded.collectAsStateWithLifecycle()
                        val pairedDecks = pairingStoreState.pairedDecks
                        val decks by discoveryService.discoveredDecks.collectAsStateWithLifecycle()
                        val isSearching by discoveryService.isSearching.collectAsStateWithLifecycle()
                        val connectionStatus by connectionManager.status.collectAsStateWithLifecycle()
                        val connectedHost by connectionManager.connectedHost.collectAsStateWithLifecycle()
                        val liveMetrics by connectionManager.liveMetrics.collectAsStateWithLifecycle()
                        val discordState by connectionManager.discordState.collectAsStateWithLifecycle()
                        val isMicLive by session.isMicLive.collectAsStateWithLifecycle()
                        val micGain by connectionManager.micGain.collectAsStateWithLifecycle()
                        val isNoiseSuppressionEnabled by connectionManager.isNoiseSuppressionEnabled.collectAsStateWithLifecycle()
                        val isEchoCancellationEnabled by connectionManager.isEchoCancellationEnabled.collectAsStateWithLifecycle()
                        val isNoiseGateEnabled by connectionManager.isNoiseGateEnabled.collectAsStateWithLifecycle()
                        val audioRoutingState by connectionManager.audioRoutingState.collectAsStateWithLifecycle()
                        val audioBridgeState by connectionManager.audioBridgeState.collectAsStateWithLifecycle()
                        val isProjectionActive by connectionManager.isProjectionActive.collectAsStateWithLifecycle()
                        val micError by connectionManager.micError.collectAsStateWithLifecycle()
                        val isCameraStreaming by connectionManager.isCameraStreaming.collectAsStateWithLifecycle()
                        val isCameraTorchEnabled by connectionManager.isCameraTorchEnabled.collectAsStateWithLifecycle()
                        val cameraLensFacing by connectionManager.cameraLensFacing.collectAsStateWithLifecycle()
                        val cameraZoomRatio by connectionManager.cameraZoomRatio.collectAsStateWithLifecycle()
                        val cameraError by connectionManager.cameraError.collectAsStateWithLifecycle()

                        val filterManager = remember { NotificationFilterManager.getInstance(this@MainActivity) }
                        val isNotifMasterEnabled by filterManager.masterEnabled.collectAsStateWithLifecycle()
                        val ignoreOngoingNotifications by filterManager.ignoreOngoing.collectAsStateWithLifecycle()
                        val privacyModeNotifications by filterManager.privacyMode.collectAsStateWithLifecycle()
                        val blockedPackages by filterManager.blockedPackages.collectAsStateWithLifecycle()

                        val isClipboardSyncEnabled by session.clipboardSyncManager.isSyncEnabled.collectAsStateWithLifecycle()
                        val skipSensitiveClipboard by session.clipboardSyncManager.skipSensitive.collectAsStateWithLifecycle()
                        val syncClipboardImages by session.clipboardSyncManager.syncImages.collectAsStateWithLifecycle()
                        val lastSyncedClipboardText by session.clipboardSyncManager.lastSyncedText.collectAsStateWithLifecycle()
                        val lastSyncedClipboardImage by session.clipboardSyncManager.lastSyncedImage.collectAsStateWithLifecycle()
                        val lastSyncedClipboardTimestamp by session.clipboardSyncManager.lastSyncTimestamp.collectAsStateWithLifecycle()
                        val lastSyncedClipboardDirection by session.clipboardSyncManager.lastSyncDirection.collectAsStateWithLifecycle()

                        val adbWirelessState by connectionManager.adbWirelessState.collectAsStateWithLifecycle()
                        val screenShareState by connectionManager.screenShareState.collectAsStateWithLifecycle()
                        val screenShareParams by session.screenSharePrefs.params.collectAsStateWithLifecycle()
                        val tempDevModeEnabled by session.tempDevModeController.isEnabled.collectAsStateWithLifecycle()
                        val hasWriteSecureSettings by session.wirelessAdbManager.hasPermission.collectAsStateWithLifecycle()
                        val isWirelessDebuggingEnabled by session.wirelessAdbManager.isEnabledOnDevice.collectAsStateWithLifecycle()
                        val isPermissionMonitoringDisabled by session.wirelessAdbManager.isPermissionMonitoringDisabled.collectAsStateWithLifecycle()
                        val lastErrorMessage by session.lastErrorMessage.collectAsStateWithLifecycle()

                        val updateManager = session.updateManager
                        val updateCheckStatus by updateManager.checkStatus.collectAsStateWithLifecycle()
                        val availableUpdate by updateManager.availableUpdate.collectAsStateWithLifecycle()
                        val latestRelease by updateManager.latestRelease.collectAsStateWithLifecycle()
                        val updateDownloadState by updateManager.downloadState.collectAsStateWithLifecycle()
                        val autoCheckUpdates by updateManager.autoCheck.collectAsStateWithLifecycle()
                        val autoInstallUpdates by updateManager.autoInstall.collectAsStateWithLifecycle()
                        val updateNotifications by updateManager.updateNotifications.collectAsStateWithLifecycle()
                        val lastUpdateCheckedAt by updateManager.lastCheckedAt.collectAsStateWithLifecycle()

                        val initialScreen = if (pairingManager.getPairedDecks().isNotEmpty()) AppScreen.CONTROL else AppScreen.HOME
                        var currentScreen by rememberSaveable { mutableStateOf(initialScreen) }
                        var previousRoot by rememberSaveable { mutableStateOf(initialScreen) }
                        var isBlackoutMode by rememberSaveable { mutableStateOf(false) }
                        // AUI-02: whether this SCAN visit actually started a pairing connect. Only
                        // then may Back / Cancel tear the connection down.
                        var pairingConnectionInitiated by rememberSaveable { mutableStateOf(false) }
                        var launchDecisionApplied by remember { mutableStateOf(false) }

                        val settingsListState = rememberLazyListState()
                        var installedApps by remember { mutableStateOf<List<NotificationAppEntry>>(emptyList()) }
                        var isLoadingApps by remember { mutableStateOf(true) }

                        LaunchedEffect(Unit) {
                            installedApps = InstalledAppsLoader.loadApps(this@MainActivity)
                            isLoadingApps = false
                        }

                        val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
                        val coroutineScope = rememberCoroutineScope()

                        fun navigateTo(target: AppScreen) {
                            if (currentScreen == AppScreen.HOME || currentScreen == AppScreen.CONTROL) {
                                previousRoot = currentScreen
                            }
                            if (target == AppScreen.SCAN) {
                                pairingConnectionInitiated = false
                            }
                            currentScreen = target
                            coroutineScope.launch { drawerState.close() }
                        }

                        fun navigateBack() {
                            when {
                                drawerState.isOpen -> coroutineScope.launch { drawerState.close() }
                                currentScreen == AppScreen.APP_NOTIFICATIONS ||
                                    currentScreen == AppScreen.UPDATES ||
                                    currentScreen == AppScreen.ABOUT -> {
                                    currentScreen = AppScreen.SETTINGS
                                }
                                currentScreen == AppScreen.SCAN -> {
                                    // AUI-02: only tear down a connection this SCAN visit started
                                    // (pairing connect). Backing out of a live session keeps it.
                                    if (PairingExitPolicy.onBack(pairingConnectionInitiated) ==
                                        PairingExitPolicy.ExitAction.DISCONNECT_SESSION
                                    ) {
                                        session.disconnect()
                                    }
                                    pairingConnectionInitiated = false
                                    currentScreen = previousRoot
                                }
                                currentScreen == AppScreen.SETTINGS || currentScreen == AppScreen.REQUEST_FEATURE -> {
                                    currentScreen = previousRoot
                                }
                                else -> finish()
                            }
                        }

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

                        val requestProjectionPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                mediaProjectionLauncher.launch(mgr.createScreenCaptureIntent())
                            } else {
                                Toast.makeText(this@MainActivity, "Phone → PC audio requires Android 10+", Toast.LENGTH_SHORT).show()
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

                        val installPermissionLauncher = rememberLauncherForActivityResult(
                            contract = ActivityResultContracts.StartActivityForResult()
                        ) { _ ->
                            val path = pendingInstallApkPath
                            if (path != null) {
                                val file = File(path)
                                if (UpdateInstaller.canInstallPackages(this@MainActivity) && file.exists()) {
                                    lastInstallLaunchPath = file.absolutePath
                                    lastInstallLaunchAtMs = SystemClock.elapsedRealtime()
                                    if (!UpdateInstaller.launchInstaller(this@MainActivity, file)) {
                                        Toast.makeText(this@MainActivity, "Could not open the installer", Toast.LENGTH_LONG).show()
                                    }
                                    pendingInstallApkPath = null
                                }
                            }
                        }

                        val requestInstall: (File) -> Unit = { file ->
                            val now = SystemClock.elapsedRealtime()
                            val duplicate = lastInstallLaunchPath == file.absolutePath &&
                                now - lastInstallLaunchAtMs < INSTALL_LAUNCH_DEDUPE_MS
                            if (!duplicate) {
                                if (UpdateInstaller.canInstallPackages(this@MainActivity)) {
                                    lastInstallLaunchPath = file.absolutePath
                                    lastInstallLaunchAtMs = now
                                    if (!UpdateInstaller.launchInstaller(this@MainActivity, file)) {
                                        Toast.makeText(this@MainActivity, "Could not open the installer", Toast.LENGTH_LONG).show()
                                    }
                                    pendingInstallApkPath = null
                                } else if (pendingInstallApkPath != file.absolutePath) {
                                    lastInstallLaunchPath = file.absolutePath
                                    lastInstallLaunchAtMs = now
                                    pendingInstallApkPath = file.absolutePath
                                    runCatching {
                                        installPermissionLauncher.launch(
                                            UpdateInstaller.buildUnknownSourcesSettingsIntent(this@MainActivity)
                                        )
                                    }.onFailure {
                                        pendingInstallApkPath = null
                                        Toast.makeText(
                                            this@MainActivity,
                                            "Allow installs from this app to update MConnect",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }
                        }

                        LaunchedEffect(Unit) {
                            launch {
                                updateManager.installRequests.collect { file ->
                                    requestInstall(file)
                                }
                            }
                            updateManager.requestInstallIfReady()
                        }

                        LaunchedEffect(Unit) {
                            // Audio preferences are idempotent (Settings persists each change
                            // immediately), so re-applying them on recreation is safe and stays
                            // independent of the connection/navigation decision below.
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
                            // AUI-01: an explicit user Disconnect must survive Activity recreation.
                            val decision = LaunchPolicy.resolveLaunchDecision(
                                hasPairedDeck = paired != null,
                                isUserDisconnected = connectionManager.isUserDisconnected,
                                connectionStatus = connectionStatus,
                                currentScreenIsHome = currentScreen == AppScreen.HOME
                            )
                            if (paired != null) {
                                if (decision.showControl) {
                                    currentScreen = AppScreen.CONTROL
                                    previousRoot = AppScreen.CONTROL
                                }
                                if (decision.autoConnect) {
                                    requestNotificationPermissionIfNeeded()
                                    session.connect(paired)
                                }
                            }
                            launchDecisionApplied = true
                            if (pendingOpenUpdates) {
                                pendingOpenUpdates = false
                                navigateTo(AppScreen.UPDATES)
                            }
                            if (pendingInstallUpdate) {
                                pendingInstallUpdate = false
                                navigateTo(AppScreen.UPDATES)
                                updateManager.installUpdate()
                            }
                        }

                        LaunchedEffect(pendingOpenUpdates, pendingInstallUpdate, launchDecisionApplied) {
                            if (!launchDecisionApplied) return@LaunchedEffect
                            if (pendingOpenUpdates) {
                                pendingOpenUpdates = false
                                navigateTo(AppScreen.UPDATES)
                            }
                            if (pendingInstallUpdate) {
                                pendingInstallUpdate = false
                                navigateTo(AppScreen.UPDATES)
                                updateManager.installUpdate()
                            }
                        }

                        LaunchedEffect(connectionStatus) {
                            when (connectionStatus) {
                                ConnectionStatus.CONNECTED -> {
                                    previousRoot = AppScreen.CONTROL
                                    if (currentScreen == AppScreen.HOME || currentScreen == AppScreen.SCAN) {
                                        currentScreen = AppScreen.CONTROL
                                    }
                                }
                                ConnectionStatus.AUTH_FAILED -> {
                                    if (currentScreen != AppScreen.SCAN) {
                                        Toast.makeText(this@MainActivity, "Authentication failed. Re-pair device.", Toast.LENGTH_LONG).show()
                                        previousRoot = AppScreen.HOME
                                        currentScreen = AppScreen.HOME
                                    }
                                }
                                ConnectionStatus.DISCONNECTED -> {
                                    val stayOnSubScreen = currentScreen in setOf(
                                        AppScreen.SCAN,
                                        AppScreen.SETTINGS,
                                        AppScreen.APP_NOTIFICATIONS,
                                        AppScreen.UPDATES,
                                        AppScreen.ABOUT,
                                        AppScreen.REQUEST_FEATURE
                                    )
                                    if (!stayOnSubScreen && (connectionManager.isUserDisconnected || (isPairingStoreLoaded && pairingManager.getPairedDecks().isEmpty()))) {
                                        previousRoot = AppScreen.HOME
                                        currentScreen = AppScreen.HOME
                                    }
                                }
                                else -> {}
                            }
                        }

                        if (isBlackoutMode && isCameraStreaming) {
                            CameraBlackoutOverlay(
                                isTorchEnabled = isCameraTorchEnabled,
                                onToggleTorch = { connectionManager.toggleCameraTorch() },
                                onExit = { isBlackoutMode = false }
                            )
                        } else {
                            val drawerGesturesEnabled = currentScreen != AppScreen.ABOUT && currentScreen != AppScreen.UPDATES

                            BackHandler(
                                enabled = drawerState.isOpen || (currentScreen != AppScreen.HOME && currentScreen != AppScreen.CONTROL)
                            ) {
                                navigateBack()
                            }

                            ModalNavigationDrawer(
                                drawerState = drawerState,
                                gesturesEnabled = drawerGesturesEnabled,
                                scrimColor = Color.Black.copy(alpha = 0.6f),
                                drawerContent = {
                                    MConnectDrawerContent(
                                        onPairNewDevice = { navigateTo(AppScreen.SCAN) },
                                        onRequestFeature = { navigateTo(AppScreen.REQUEST_FEATURE) },
                                        onOpenSettings = { navigateTo(AppScreen.SETTINGS) }
                                    )
                                }
                            ) {
                                val openMenu: () -> Unit = { coroutineScope.launch { drawerState.open() } }

                                when (currentScreen) {
                                    AppScreen.HOME -> {
                                        HomeScreen(
                                            pairedDecks = pairedDecks,
                                            discoveredDecks = decks,
                                            isSearching = isSearching,
                                            connectionStatus = connectionStatus,
                                            onOpenMenu = openMenu,
                                            onOpenScan = { navigateTo(AppScreen.SCAN) },
                                            onRefresh = {
                                                discoveryService.stopDiscovery()
                                                discoveryService.startDiscovery()
                                            },
                                            onConnectSavedDeck = { saved, liveMatch ->
                                                val target = if (liveMatch != null && liveMatch.endpoint.isNotBlank()) {
                                                    saved.copy(lastKnownEndpoint = liveMatch.endpoint).also {
                                                        pairingManager.updatePairedDeck(it)
                                                    }
                                                } else {
                                                    saved
                                                }
                                                requestNotificationPermissionIfNeeded()
                                                session.connect(target)
                                                previousRoot = AppScreen.CONTROL
                                                currentScreen = AppScreen.CONTROL
                                            }
                                        )
                                    }

                                    AppScreen.CONTROL -> {
                                        ControlScreen(
                                            connectedHost = connectedHost,
                                            liveMetrics = liveMetrics,
                                            isMicActive = isMicLive || discordState?.isMicActive == true,
                                            isCameraStreaming = isCameraStreaming,
                                            isScreenShareActive = screenShareState.active,
                                            isDiscordRecording = discordState?.isRecording == true,
                                            isWirelessAdbConnected = adbWirelessState.connected,
                                            audioBridgeState = audioBridgeState,
                                            isProjectionActive = isProjectionActive,
                                            lastSyncedClipboardText = lastSyncedClipboardText,
                                            lastSyncedClipboardImage = lastSyncedClipboardImage,
                                            lastSyncedClipboardTimestamp = lastSyncedClipboardTimestamp,
                                            lastSyncedClipboardDirection = lastSyncedClipboardDirection,
                                            onOpenMenu = openMenu,
                                            onDisconnect = {
                                                session.disconnect()
                                                previousRoot = AppScreen.HOME
                                                currentScreen = AppScreen.HOME
                                            },
                                            onToggleMic = {
                                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                                    DeckService.setMic(this@MainActivity, !session.isMicLive.value)
                                                } else {
                                                    recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                }
                                            },
                                            onToggleCamera = {
                                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                                    connectionManager.toggleCamera(this@MainActivity)
                                                } else {
                                                    cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                                }
                                            },
                                            onToggleScreenShare = {
                                                if (screenShareState.active) {
                                                    session.stopScreenShare { ok, msg ->
                                                        if (!ok && msg.isNotBlank()) {
                                                            runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
                                                        }
                                                    }
                                                } else {
                                                    // Reached only after the confirmation dialog (when needed):
                                                    // enablement is routed through TempDevModeController.
                                                    session.startScreenShareConfirmed(screenShareParams) { ok, msg ->
                                                        if (!ok && msg.isNotBlank()) {
                                                            runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
                                                        }
                                                    }
                                                }
                                            },
                                            screenShareNeedsAdbConfirmation = ScreenShareAdbPolicy.requiresConfirmation(
                                                hasWriteSecureSettings = hasWriteSecureSettings,
                                                isWirelessDebuggingEnabled = isWirelessDebuggingEnabled
                                            ),
                                            onToggleRecord = {
                                                connectionManager.toggleDiscordRecord { result ->
                                                    if (!result.success && result.message.isNotBlank()) {
                                                        runOnUiThread { Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show() }
                                                    }
                                                }
                                            },
                                            onSendClipboard = {
                                                session.clipboardSyncManager.readAndSendCurrentClipboard { _, msg ->
                                                    if (msg.isNotBlank()) {
                                                        runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
                                                    }
                                                }
                                            },
                                            onCycleAudioBridge = {
                                                when (audioBridgeState.activeDirection) {
                                                    "off" -> connectionManager.startAudioBridge("pc_to_phone")
                                                    "pc_to_phone" -> {
                                                        connectionManager.startAudioBridge("phone_to_pc")
                                                        if (!isProjectionActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                                            requestProjectionPermission()
                                                        }
                                                    }
                                                    else -> connectionManager.stopAudioBridge()
                                                }
                                            },
                                            onRequestProjectionPermission = requestProjectionPermission,
                                            onToggleWirelessAdb = {
                                                if (adbWirelessState.connected) {
                                                    session.disconnectWirelessAdb { ok, msg ->
                                                        if (!ok && msg.isNotBlank()) {
                                                            runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
                                                        }
                                                    }
                                                } else {
                                                    session.enableAndConnectWirelessAdb { ok, msg ->
                                                        if (!ok && msg.isNotBlank()) {
                                                            runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
                                                        }
                                                    }
                                                }
                                            },
                                            onVolumeUp = { connectionManager.sendCommand("audio_volume_up") },
                                            onVolumeDown = { connectionManager.sendCommand("audio_volume_down") },
                                            onToggleMute = { connectionManager.sendCommand("audio_mute_toggle") },
                                            onKillProcess = { pid, callback ->
                                                connectionManager.killProcess(pid) { result ->
                                                    callback(result.success, result.message)
                                                }
                                            }
                                        )
                                    }

                                    AppScreen.SCAN -> {
                                        PairingScreen(
                                            connectionStatus = connectionStatus,
                                            lastErrorMessage = lastErrorMessage,
                                            onOpenMenu = openMenu,
                                            onBack = { navigateBack() },
                                            onCancelPairing = {
                                                // AUI-02: only disconnect when this SCAN visit started pairing;
                                                // use session.disconnect() so service/temp-dev-mode cleanup runs.
                                                if (PairingExitPolicy.onCancelPairing(pairingConnectionInitiated) ==
                                                    PairingExitPolicy.ExitAction.DISCONNECT_SESSION
                                                ) {
                                                    pairingConnectionInitiated = false
                                                    session.disconnect()
                                                }
                                            },
                                            onPairSuccess = { payload ->
                                                pairingConnectionInitiated = true
                                                val pairedDeck = PairedDeck(
                                                    daemonId = payload.daemonId,
                                                    deviceName = payload.deviceName,
                                                    lastKnownEndpoint = payload.endpoint,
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

                                    AppScreen.SETTINGS -> {
                                        SettingsScreen(
                                            appVersionLabel = appVersionLabel,
                                            colorPreset = themeState.preset,
                                            useWallpaperColors = themeState.useWallpaperColors,
                                            onSelectColorPreset = { session.themePrefs.selectPreset(it) },
                                            onToggleWallpaperColors = { session.themePrefs.setUseWallpaperColors(it) },
                                            isBatteryOptimizationExempt = isBatteryOptimizationExempt,
                                            onDisableBatteryOptimization = { requestDisableBatteryOptimization() },
                                            autoAudioRoutingEnabled = audioRoutingState.enabled,
                                            onToggleAutoAudioRouting = { enabled ->
                                                connectionManager.toggleAutoAudioRouting(enabled)
                                            },
                                            mutePcSpeakers = audioBridgeState.mutePcSpeakers,
                                            onToggleMutePcSpeakers = { mute ->
                                                connectionManager.setAudioBridgeMode(
                                                    autoEnabled = audioBridgeState.autoEnabled,
                                                    mutePcSpeakers = mute
                                                )
                                            },
                                            autoBridgeEnabled = audioBridgeState.autoEnabled,
                                            onToggleAutoBridge = { enabled ->
                                                connectionManager.setAudioBridgeMode(autoEnabled = enabled)
                                            },
                                            micGain = micGain,
                                            onSetMicGain = { newGain ->
                                                connectionManager.setMicGain(newGain)
                                                getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                                                    .edit().putFloat("mic_gain", newGain).apply()
                                            },
                                            isNoiseSuppressionEnabled = isNoiseSuppressionEnabled,
                                            onSetNoiseSuppression = { enabled ->
                                                connectionManager.setNoiseSuppression(enabled)
                                                getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                                                    .edit().putBoolean("mic_ns", enabled).apply()
                                            },
                                            isEchoCancellationEnabled = isEchoCancellationEnabled,
                                            onSetEchoCancellation = { enabled ->
                                                connectionManager.setEchoCancellation(enabled)
                                                getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                                                    .edit().putBoolean("mic_aec", enabled).apply()
                                            },
                                            isNoiseGateEnabled = isNoiseGateEnabled,
                                            onSetNoiseGate = { enabled ->
                                                connectionManager.setNoiseGate(enabled)
                                                getSharedPreferences("desx_audio_prefs", Context.MODE_PRIVATE)
                                                    .edit().putBoolean("mic_gate", enabled).apply()
                                            },
                                            isCameraStreaming = isCameraStreaming,
                                            cameraLensFacing = cameraLensFacing,
                                            onSelectCameraLens = { desiredFacing ->
                                                if (desiredFacing != cameraLensFacing) {
                                                    connectionManager.switchCameraLens(this@MainActivity)
                                                }
                                            },
                                            isCameraTorchEnabled = isCameraTorchEnabled,
                                            onToggleCameraTorch = { connectionManager.toggleCameraTorch() },
                                            cameraZoomRatio = cameraZoomRatio,
                                            onSetCameraZoom = { zoom -> connectionManager.setCameraZoom(zoom) },
                                            onEnterBlackoutMode = { isBlackoutMode = true },
                                            screenShareParams = screenShareParams,
                                            onSelectScreenPreset = { preset -> session.screenSharePrefs.selectPreset(preset) },
                                            onUpdateScreenAudio = { audio ->
                                                session.screenSharePrefs.updateFlags(audio = audio)
                                            },
                                            onUpdateScreenTurnOff = { turnOff ->
                                                session.screenSharePrefs.updateFlags(turnScreenOff = turnOff)
                                            },
                                            onUpdateScreenStayAwake = { stayAwake ->
                                                session.screenSharePrefs.updateFlags(stayAwake = stayAwake)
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
                                            onOpenDeveloperOptions = { session.wirelessAdbManager.openDeveloperOptions() },
                                            tempDevModeEnabled = tempDevModeEnabled,
                                            hasWriteSecureSettings = hasWriteSecureSettings,
                                            isPermissionMonitoringDisabled = isPermissionMonitoringDisabled,
                                            onToggleTempDevMode = { enabled ->
                                                val result = session.setTempDevModeEnabled(enabled)
                                                if (result.isFailure) {
                                                    Toast.makeText(
                                                        this@MainActivity,
                                                        "Grant WRITE_SECURE_SETTINGS once via USB setup below",
                                                        Toast.LENGTH_LONG
                                                    ).show()
                                                }
                                            },
                                            isClipboardSyncEnabled = isClipboardSyncEnabled,
                                            onSetClipboardSyncEnabled = { enabled ->
                                                session.clipboardSyncManager.setSyncEnabled(enabled)
                                            },
                                            skipSensitiveClipboard = skipSensitiveClipboard,
                                            onSetSkipSensitiveClipboard = { skip ->
                                                session.clipboardSyncManager.setSkipSensitive(skip)
                                            },
                                            syncClipboardImages = syncClipboardImages,
                                            onSetSyncClipboardImages = { enabled ->
                                                session.clipboardSyncManager.setSyncImages(enabled)
                                            },
                                            onPushClipboard = { session.clipboardSyncManager.readAndSendCurrentClipboard() },
                                            onPullClipboard = { connectionManager.queryDesktopClipboard { _, _ -> } },
                                            isNotificationSyncEnabled = isNotifMasterEnabled,
                                            onSetNotificationSyncEnabled = { filterManager.setMasterEnabled(it) },
                                            ignoreOngoingNotifications = ignoreOngoingNotifications,
                                            onSetIgnoreOngoingNotifications = { filterManager.setIgnoreOngoing(it) },
                                            privacyModeNotifications = privacyModeNotifications,
                                            onSetPrivacyModeNotifications = { filterManager.setPrivacyMode(it) },
                                            appNotificationsSummary = if (isLoadingApps) {
                                                "Choose which apps forward to your PC"
                                            } else {
                                                val allowed = installedApps.count { it.packageName !in blockedPackages }
                                                "$allowed / ${installedApps.size} allowed"
                                            },
                                            onOpenAppNotifications = { navigateTo(AppScreen.APP_NOTIFICATIONS) },
                                            onOpenMenu = openMenu,
                                            onOpenUpdates = { navigateTo(AppScreen.UPDATES) },
                                            onOpenAbout = { navigateTo(AppScreen.ABOUT) },
                                            listState = settingsListState
                                        )
                                    }

                                    AppScreen.APP_NOTIFICATIONS -> {
                                        AppNotificationsScreen(
                                            installedApps = installedApps,
                                            isLoadingApps = isLoadingApps,
                                            blockedNotificationPackages = blockedPackages,
                                            onToggleNotificationPackage = { filterManager.togglePackage(it) },
                                            onOpenMenu = openMenu,
                                            onBack = { navigateBack() }
                                        )
                                    }

                                    AppScreen.UPDATES -> {
                                        UpdatesScreen(
                                            appVersionLabel = appVersionLabel,
                                            checkStatus = updateCheckStatus,
                                            availableUpdate = availableUpdate,
                                            latestRelease = latestRelease,
                                            downloadState = updateDownloadState,
                                            autoCheck = autoCheckUpdates,
                                            autoInstall = autoInstallUpdates,
                                            updateNotifications = updateNotifications,
                                            lastCheckedAt = lastUpdateCheckedAt,
                                            onCheckForUpdates = {
                                                coroutineScope.launch {
                                                    updateManager.checkForUpdate(dev.desx.update.UpdateCheckTrigger.MANUAL)
                                                }
                                            },
                                            onInstallUpdate = { updateManager.installUpdate() },
                                            onSetAutoCheck = { updateManager.setAutoCheck(it) },
                                            onSetAutoInstall = { updateManager.setAutoInstall(it) },
                                            onSetUpdateNotifications = { updateManager.setUpdateNotifications(it) },
                                            onOpenNotificationSettings = { openAppNotificationSettings() },
                                            onOpenReleasePage = { url ->
                                                runCatching {
                                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                                }
                                            },
                                            onBack = { navigateBack() }
                                        )
                                    }

                                    AppScreen.ABOUT -> {
                                        AboutScreen(onBack = { navigateBack() })
                                    }

                                    AppScreen.REQUEST_FEATURE -> {
                                        RequestFeatureScreen(
                                            onOpenMenu = openMenu,
                                            onBack = { navigateBack() }
                                        )
                                    }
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
        captureUpdateIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        discoveryService.startDiscovery()
        discoveryService.triggerDiscoveryBurst()
        if (::session.isInitialized) {
            session.updateManager.notifyAppForeground(true)
            if (pendingInstallApkPath == null) {
                session.updateManager.requestInstallIfReady()
            }
        }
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
        if (::session.isInitialized) {
            session.updateManager.notifyAppForeground(false)
        }
        // Discovery is application-scoped under DeckSession so background reconnections continue
    }

    override fun onDestroy() {
        super.onDestroy()
        // The deck session is application-scoped on purpose: Activity recreation
        // (rotation, theme change) must not drop the socket or the microphone.
    }

    private companion object {
        private const val INSTALL_LAUNCH_DEDUPE_MS = 1500L
    }
}

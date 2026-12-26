package dev.desx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.desx.audio.MicSourceMode
import dev.desx.connection.ConnectionStatus
import dev.desx.model.*
import dev.desx.screen.ScreenSharePreset
import dev.desx.ui.cards.ToolsAndDevicesTab
import dev.desx.ui.components.DeckHeader
import dev.desx.ui.macro.MacroDeckTab
import dev.desx.ui.sheets.SystemMetricsSheet
import dev.desx.ui.theme.*
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeckScreen(
    connectedHost: String?,
    connectionStatus: ConnectionStatus,
    liveMetrics: SystemMetricsData?,
    obsState: ObsStateData? = null,
    discordState: DiscordVcStateData? = null,
    syncedChunksCount: Int = 0,
    lastSavedRecording: String? = null,
    micLevel: Float = 0f,
    micGain: Float = 1.5f,
    onSetMicGain: (Float) -> Unit = {},
    micSourceMode: MicSourceMode = MicSourceMode.MIC,
    onSetMicSourceMode: (MicSourceMode) -> Unit = {},
    isNoiseSuppressionEnabled: Boolean = true,
    onSetNoiseSuppression: (Boolean) -> Unit = {},
    isEchoCancellationEnabled: Boolean = true,
    onSetEchoCancellation: (Boolean) -> Unit = {},
    isNoiseGateEnabled: Boolean = true,
    onSetNoiseGate: (Boolean) -> Unit = {},
    tiles: List<DeckTile>,
    onTriggerAction: (String, (Boolean, String) -> Unit) -> Unit,
    onKillProcess: (Long, (Boolean, String) -> Unit) -> Unit = { _, _ -> },
    onSetObsScene: (String, (Boolean, String) -> Unit) -> Unit = { _, _ -> },
    onToggleObsRecord: ((Boolean, String) -> Unit) -> Unit = { _ -> },
    onToggleObsVirtualCam: ((Boolean, String) -> Unit) -> Unit = { _ -> },
    onToggleObsWindow: ((Boolean, String) -> Unit) -> Unit = { _ -> },
    onToggleObsSource: (String, Long, Boolean, (Boolean, String) -> Unit) -> Unit = { _, _, _, _ -> },
    onToggleDiscordRecord: ((Boolean, String) -> Unit) -> Unit = { _ -> },
    onToggleDiscordMic: ((Boolean, String) -> Unit) -> Unit = { _ -> },
    audioRoutingState: AudioRoutingStateData = AudioRoutingStateData(),
    onToggleAutoAudioRoute: () -> Unit = {},
    onRouteAudioNow: () -> Unit = {},
    audioBridgeState: AudioBridgeStateData = AudioBridgeStateData(),
    isProjectionActive: Boolean = false,
    onSelectBridgeDirection: (String) -> Unit = {},
    onToggleAutoBridge: (Boolean) -> Unit = {},
    onToggleMutePcSpeakers: (Boolean) -> Unit = {},
    onRequestProjectionPermission: () -> Unit = {},
    cameraState: CameraStateData = CameraStateData(),
    isCameraStreaming: Boolean = false,
    isCameraTorchEnabled: Boolean = false,
    cameraLensFacing: Int = androidx.camera.core.CameraSelector.LENS_FACING_BACK,
    cameraZoomRatio: Float = 1.0f,
    cameraError: String? = null,
    onToggleCamera: () -> Unit = {},
    onToggleCameraTorch: () -> Unit = {},
    onSwitchCameraLens: () -> Unit = {},
    onSetCameraZoom: (Float) -> Unit = {},
    onClearCameraError: () -> Unit = {},
    isNotificationSyncEnabled: Boolean = true,
    isNotificationPermissionGranted: Boolean = false,
    blockedNotificationsCount: Int = 0,
    onToggleNotificationSync: (Boolean) -> Unit = {},
    onOpenNotificationFilterSheet: () -> Unit = {},
    isClipboardSyncEnabled: Boolean = true,
    lastSyncedClipboardText: String? = null,
    lastSyncedClipboardTimestamp: Long = 0L,
    lastSyncedClipboardDirection: String = "idle",
    onToggleClipboardSync: () -> Unit = {},
    onPushClipboard: () -> Unit = {},
    onPullClipboard: () -> Unit = {},
    isBatteryOptimizationExempt: Boolean = true,
    onDisableBatteryOptimization: () -> Unit = {},
    adbWirelessState: AdbWirelessStateData = AdbWirelessStateData(),
    screenShareState: ScreenShareStateData = ScreenShareStateData(),
    screenShareParams: ScreenShareStartParams = ScreenShareStartParams(),
    hasAdbPermission: Boolean = false,
    isAdbEnabledOnDevice: Boolean = false,
    onConnectWirelessAdb: () -> Unit = {},
    onDisconnectWirelessAdb: () -> Unit = {},
    onPairWirelessAdb: (String) -> Unit = {},
    onStartScreenShare: () -> Unit = {},
    onStopScreenShare: () -> Unit = {},
    onSelectScreenPreset: (ScreenSharePreset) -> Unit = {},
    onUpdateScreenFlags: (Boolean, Boolean, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _, _ -> },
    onOpenDeveloperOptions: () -> Unit = {},
    onDisconnect: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var showTasksSheet by rememberSaveable { mutableStateOf(false) }
    var isBlackoutMode by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    if (isBlackoutMode && isCameraStreaming) {
        CameraBlackoutOverlay(
            isTorchEnabled = isCameraTorchEnabled,
            onToggleTorch = onToggleCameraTorch,
            onExit = { isBlackoutMode = false }
        )
    } else {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                Column {
                    DeckHeader(
                        connectedHost = connectedHost,
                        connectionStatus = connectionStatus,
                        liveMetrics = liveMetrics,
                        onOpenTasksSheet = { showTasksSheet = true },
                        onDisconnect = onDisconnect
                    )

                    TabRow(
                        selectedTabIndex = selectedTab,
                        containerColor = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.primary,
                        divider = {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    ) {
                        Tab(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.Tune,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        "Tools & Devices",
                                        fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Normal
                                    )
                                    if (isCameraStreaming || discordState?.isMicActive == true || audioRoutingState.isConnected || audioBridgeState.activeDirection != "off") {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.extendedColorScheme.success)
                                        )
                                    }
                                }
                            },
                            selectedContentColor = MaterialTheme.colorScheme.primary,
                            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Tab(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.GridView,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        "Macro Deck",
                                        fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            },
                            selectedContentColor = MaterialTheme.colorScheme.primary,
                            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            containerColor = MaterialTheme.colorScheme.background
        ) { padding ->
            when (selectedTab) {
                0 -> ToolsAndDevicesTab(
                    audioRoutingState = audioRoutingState,
                    onToggleAutoAudioRoute = onToggleAutoAudioRoute,
                    onRouteAudioNow = onRouteAudioNow,
                    audioBridgeState = audioBridgeState,
                    isProjectionActive = isProjectionActive,
                    onSelectBridgeDirection = onSelectBridgeDirection,
                    onToggleAutoBridge = onToggleAutoBridge,
                    onToggleMutePcSpeakers = onToggleMutePcSpeakers,
                    onRequestProjectionPermission = onRequestProjectionPermission,
                    isNotificationSyncEnabled = isNotificationSyncEnabled,
                    isNotificationPermissionGranted = isNotificationPermissionGranted,
                    blockedCount = blockedNotificationsCount,
                    onToggleNotificationSync = onToggleNotificationSync,
                    onOpenNotificationFilterSheet = onOpenNotificationFilterSheet,
                    isClipboardSyncEnabled = isClipboardSyncEnabled,
                    lastSyncedClipboardText = lastSyncedClipboardText,
                    lastSyncedClipboardTimestamp = lastSyncedClipboardTimestamp,
                    lastSyncedClipboardDirection = lastSyncedClipboardDirection,
                    connectionStatus = connectionStatus,
                    onToggleClipboardSync = onToggleClipboardSync,
                    onPushClipboard = onPushClipboard,
                    onPullClipboard = onPullClipboard,
                    cameraState = cameraState,
                    isStreaming = isCameraStreaming,
                    isTorchEnabled = isCameraTorchEnabled,
                    lensFacing = cameraLensFacing,
                    zoomRatio = cameraZoomRatio,
                    cameraError = cameraError,
                    onToggleCamera = onToggleCamera,
                    onToggleTorch = onToggleCameraTorch,
                    onSwitchLens = onSwitchCameraLens,
                    onSetZoom = onSetCameraZoom,
                    onEnterBlackoutMode = { isBlackoutMode = true },
                    onClearCameraError = onClearCameraError,
                    discordState = discordState,
                    syncedChunksCount = syncedChunksCount,
                    lastSavedRecording = lastSavedRecording,
                    micLevel = micLevel,
                    micGain = micGain,
                    onSetMicGain = onSetMicGain,
                    micSourceMode = micSourceMode,
                    onSetMicSourceMode = onSetMicSourceMode,
                    isNoiseSuppressionEnabled = isNoiseSuppressionEnabled,
                    onSetNoiseSuppression = onSetNoiseSuppression,
                    isEchoCancellationEnabled = isEchoCancellationEnabled,
                    onSetEchoCancellation = onSetEchoCancellation,
                    isNoiseGateEnabled = isNoiseGateEnabled,
                    onSetNoiseGate = onSetNoiseGate,
                    onToggleDiscordRecord = onToggleDiscordRecord,
                    onToggleDiscordMic = onToggleDiscordMic,
                    obsState = obsState,
                    onSetObsScene = onSetObsScene,
                    onToggleObsRecord = onToggleObsRecord,
                    onToggleObsVirtualCam = onToggleObsVirtualCam,
                    onToggleObsWindow = onToggleObsWindow,
                    onToggleObsSource = onToggleObsSource,
                    isBatteryOptimizationExempt = isBatteryOptimizationExempt,
                    onDisableBatteryOptimization = onDisableBatteryOptimization,
                    adbWirelessState = adbWirelessState,
                    screenShareState = screenShareState,
                    screenShareParams = screenShareParams,
                    hasAdbPermission = hasAdbPermission,
                    isAdbEnabledOnDevice = isAdbEnabledOnDevice,
                    onConnectWirelessAdb = onConnectWirelessAdb,
                    onDisconnectWirelessAdb = onDisconnectWirelessAdb,
                    onPairWirelessAdb = onPairWirelessAdb,
                    onStartScreenShare = onStartScreenShare,
                    onStopScreenShare = onStopScreenShare,
                    onSelectScreenPreset = onSelectScreenPreset,
                    onUpdateScreenFlags = onUpdateScreenFlags,
                    onOpenDeveloperOptions = onOpenDeveloperOptions,
                    onShowSnackbar = { msg ->
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar(msg)
                        }
                    },
                    modifier = Modifier.padding(padding)
                )

                1 -> MacroDeckTab(
                    tiles = tiles,
                    isCameraStreaming = isCameraStreaming,
                    cameraResolution = cameraState.resolution,
                    isDiscordMicActive = discordState?.isMicActive == true,
                    onNavigateToTools = { selectedTab = 0 },
                    onTriggerAction = onTriggerAction,
                    modifier = Modifier.padding(padding)
                )
            }
        }
    }

    if (showTasksSheet && liveMetrics != null) {
        SystemMetricsSheet(
            liveMetrics = liveMetrics,
            onDismiss = { showTasksSheet = false },
            onKillProcess = onKillProcess,
            onShowSnackbar = { msg ->
                coroutineScope.launch {
                    snackbarHostState.showSnackbar(
                        message = msg,
                        duration = SnackbarDuration.Short
                    )
                }
            }
        )
    }
}

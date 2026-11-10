package dev.desx.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.desx.audio.MicSourceMode
import dev.desx.connection.ConnectionStatus
import dev.desx.model.*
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
    onDisconnect: () -> Unit
) {
    var selectedTab by remember { mutableStateOf(0) }
    var showTasksSheet by remember { mutableStateOf(false) }
    var isBlackoutMode by remember { mutableStateOf(false) }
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
                        containerColor = DeckDarkBg,
                        contentColor = DeckAccent,
                        divider = {
                            HorizontalDivider(color = DeckSurfaceVariant)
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
                                    if (isCameraStreaming || discordState?.isMicActive == true || audioRoutingState.isConnected) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(DeckSuccess)
                                        )
                                    }
                                }
                            },
                            selectedContentColor = DeckAccent,
                            unselectedContentColor = DeckTextSecondary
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
                            selectedContentColor = DeckAccent,
                            unselectedContentColor = DeckTextSecondary
                        )
                    }
                }
            },
            containerColor = DeckDarkBg
        ) { padding ->
            when (selectedTab) {
                1 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        // Ambient quick-status banners if active background hardware is engaged
                        if (isCameraStreaming) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = DeckSuccess.copy(alpha = 0.15f),
                                border = BorderStroke(1.dp, DeckSuccess.copy(alpha = 0.4f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp)
                                    .clickable { selectedTab = 0 }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(DeckSuccess)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Virtual Camera LIVE (${cameraState.resolution})",
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontWeight = FontWeight.Bold,
                                                color = DeckSuccess
                                            )
                                        )
                                    }
                                    Text(
                                        text = "Manage in Tools ▾",
                                        style = MaterialTheme.typography.labelSmall.copy(color = DeckTextSecondary)
                                    )
                                }
                            }
                        }

                        if (discordState?.isMicActive == true) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = DeckAccent.copy(alpha = 0.15f),
                                border = BorderStroke(1.dp, DeckAccent.copy(alpha = 0.4f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 12.dp)
                                    .clickable { selectedTab = 0 }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.Mic,
                                            contentDescription = null,
                                            tint = DeckAccent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Phone Microphone LIVE",
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontWeight = FontWeight.Bold,
                                                color = DeckAccent
                                            )
                                        )
                                    }
                                    Text(
                                        text = "Manage in Tools ▾",
                                        style = MaterialTheme.typography.labelSmall.copy(color = DeckTextSecondary)
                                    )
                                }
                            }
                        }

                        DeckTileGrid(
                            tiles = tiles,
                            onTriggerAction = onTriggerAction,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                0 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        item {
                            BluetoothAudioCard(
                                audioRoutingState = audioRoutingState,
                                onToggleAutoRoute = onToggleAutoAudioRoute,
                                onRouteNow = onRouteAudioNow
                            )
                        }

                        item {
                            NotificationSyncCard(
                                isMasterEnabled = isNotificationSyncEnabled,
                                isPermissionGranted = isNotificationPermissionGranted,
                                blockedCount = blockedNotificationsCount,
                                onToggleMaster = onToggleNotificationSync,
                                onOpenFilterSheet = onOpenNotificationFilterSheet
                            )
                        }

                        item {
                            ClipboardControlCard(
                                isSyncEnabled = isClipboardSyncEnabled,
                                lastSyncedText = lastSyncedClipboardText,
                                lastSyncTimestamp = lastSyncedClipboardTimestamp,
                                lastSyncDirection = lastSyncedClipboardDirection,
                                isConnected = connectionStatus == ConnectionStatus.CONNECTED,
                                onToggleSync = onToggleClipboardSync,
                                onPushClipboard = onPushClipboard,
                                onPullClipboard = onPullClipboard
                            )
                        }

                        item {
                            CameraControlCard(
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
                                onClearError = onClearCameraError
                            )
                        }

                        if (discordState != null &&
                            (discordState.inVc || discordState.isRecording || discordState.isMicActive)
                        ) {
                            item {
                                DiscordVcCard(
                                    discordState = discordState,
                                    syncedChunksCount = syncedChunksCount,
                                    lastSavedRecording = lastSavedRecording,
                                    micLevelProvider = { micLevel },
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
                                    onToggleDiscordMic = onToggleDiscordMic
                                )
                            }
                        }

                        if (obsState?.isRunning == true) {
                            item {
                                ObsStudioCard(
                                    obsState = obsState,
                                    onSetObsScene = onSetObsScene,
                                    onToggleObsRecord = onToggleObsRecord,
                                    onToggleObsVirtualCam = onToggleObsVirtualCam,
                                    onToggleObsWindow = onToggleObsWindow,
                                    onToggleObsSource = onToggleObsSource,
                                    onShowSnackbar = { msg ->
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar(msg)
                                        }
                                    }
                                )
                            }
                        }

                        item {
                            Spacer(modifier = Modifier.height(16.dp))
                        }
                    }
                }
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

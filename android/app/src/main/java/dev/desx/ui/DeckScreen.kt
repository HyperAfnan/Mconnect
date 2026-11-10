package dev.desx.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.connection.ConnectionStatus
import dev.desx.model.DeckTile
import dev.desx.model.SystemMetricsData
import dev.desx.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import dev.desx.audio.MicSourceMode
import dev.desx.model.AudioRoutingStateData
import dev.desx.model.CameraStateData
import dev.desx.model.DiscordVcStateData
import dev.desx.model.ObsStateData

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
                                        Icons.Default.GridView,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        "Macro Deck",
                                        fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Normal
                                    )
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
                                        Icons.Default.Tune,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        "Tools & Devices",
                                        fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Normal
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
                    }
                }
            },
            containerColor = DeckDarkBg
        ) { padding ->
            when (selectedTab) {
                0 -> {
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
                                    .clickable { selectedTab = 1 }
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
                                    .clickable { selectedTab = 1 }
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
                1 -> {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeckHeader(
    connectedHost: String?,
    connectionStatus: ConnectionStatus,
    liveMetrics: SystemMetricsData?,
    onOpenTasksSheet: () -> Unit,
    onDisconnect: () -> Unit
) {
    TopAppBar(
        title = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(
                                when (connectionStatus) {
                                    ConnectionStatus.CONNECTED -> DeckSuccess
                                    ConnectionStatus.RECONNECTING, ConnectionStatus.CONNECTING -> DeckWarning
                                    else -> DeckDanger
                                }
                            )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = connectedHost ?: "Arch Linux",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                Text(
                    text = when (connectionStatus) {
                        ConnectionStatus.CONNECTED -> "Deck Active • WebSocket Ready"
                        ConnectionStatus.RECONNECTING -> "Reconnecting..."
                        else -> "Connecting..."
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp, color = DeckTextSecondary)
                )
            }
        },
        actions = {
            liveMetrics?.let { metrics ->
                val ramBadgeBg = if (metrics.highMemoryWarning) DeckDanger.copy(alpha = 0.25f) else DeckSurfaceVariant
                val ramBadgeText = if (metrics.highMemoryWarning) DeckDanger else DeckAccent
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = ramBadgeBg,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .clickable { onOpenTasksSheet() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "RAM ${metrics.ramPercent}% ▾",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = ramBadgeText,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }
            }
            TextButton(onClick = onDisconnect) {
                Text("Disconnect", color = DeckDanger, fontWeight = FontWeight.SemiBold)
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DeckDarkBg)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SystemMetricsSheet(
    liveMetrics: SystemMetricsData,
    onDismiss: () -> Unit,
    onKillProcess: (Long, (Boolean, String) -> Unit) -> Unit,
    onShowSnackbar: (String) -> Unit
) {
    var killingPid by remember { mutableStateOf<Long?>(null) }
    val killedPids = remember { mutableStateListOf<Long>() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DeckSurface,
        contentColor = DeckTextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "High RAM Tasks",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Host Memory: ${liveMetrics.ramUsedMb} MB / ${liveMetrics.ramTotalMb} MB (${liveMetrics.ramPercent}%)",
                        style = MaterialTheme.typography.bodyMedium.copy(color = DeckTextSecondary, fontSize = 13.sp)
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = DeckTextSecondary)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            val activeTasks = liveMetrics.tasks.filterNot { killedPids.contains(it.pid) }
            if (activeTasks.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("No high memory processes detected", color = DeckTextSecondary)
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(activeTasks, key = { it.pid }) { task ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = DeckSurfaceVariant),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = task.name,
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontWeight = FontWeight.Bold,
                                                color = DeckTextPrimary
                                            )
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = DeckDarkBg
                                        ) {
                                            Text(
                                                text = "PID ${task.pid}",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    color = DeckTextSecondary,
                                                    fontSize = 10.sp
                                                ),
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        val memColor = if (task.percent > 5f) DeckDanger else if (task.percent > 2f) DeckWarning else DeckAccent
                                        Text(
                                            text = "${task.rssMb} MB",
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                color = memColor
                                            )
                                        )
                                        Text(
                                            text = " • ${task.percent}% RAM",
                                            style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary)
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    val progress = (task.percent / 15f).coerceIn(0.05f, 1f)
                                    val barColor = if (task.percent > 5f) DeckDanger else if (task.percent > 2f) DeckWarning else DeckAccent
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier
                                            .fillMaxWidth(0.9f)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp)),
                                        color = barColor,
                                        trackColor = DeckDarkBg
                                    )
                                }

                                Button(
                                    onClick = {
                                        killingPid = task.pid
                                        onKillProcess(task.pid) { success, msg ->
                                            killingPid = null
                                            if (success) {
                                                killedPids.add(task.pid)
                                            }
                                            onShowSnackbar(if (success) "Ended ${task.name}" else "Failed: $msg")
                                        }
                                    },
                                    enabled = killingPid != task.pid,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = DeckDanger.copy(alpha = 0.2f),
                                        contentColor = DeckDanger
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    if (killingPid == task.pid) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = DeckDanger
                                        )
                                    } else {
                                        Text("End", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DeckTileButton(
    tile: DeckTile,
    onTrigger: (((Boolean, String) -> Unit) -> Unit)
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    var executionStatus by remember { mutableStateOf<Boolean?>(null) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.94f else 1f,
        animationSpec = tween(durationMillis = 80),
        label = "tile_scale"
    )

    val borderColor by animateColorAsState(
        targetValue = when (executionStatus) {
            true -> DeckSuccess
            false -> DeckDanger
            null -> if (isPressed) DeckAccent else DeckBorder
        },
        animationSpec = tween(durationMillis = 200),
        label = "tile_border"
    )

    val iconVector: ImageVector = when (tile.iconName) {
        "volume_up" -> Icons.AutoMirrored.Filled.VolumeUp
        "volume_down" -> Icons.AutoMirrored.Filled.VolumeDown
        "volume_off" -> Icons.AutoMirrored.Filled.VolumeOff
        "language" -> Icons.Default.Language
        "terminal" -> Icons.Default.Terminal
        "lock" -> Icons.Default.Lock
        else -> Icons.Default.SmartButton
    }

    val tileBaseColor = runCatching { Color(android.graphics.Color.parseColor(tile.colorHex)) }.getOrDefault(DeckAccent)

    Card(
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        shape = RoundedCornerShape(16.dp),
        border = CardDefaults.outlinedCardBorder().copy(brush = androidx.compose.ui.graphics.SolidColor(borderColor)),
        modifier = Modifier
            .fillMaxWidth()
            .height(130.dp)
            .scale(scale)
            .clickable(
                interactionSource = interactionSource,
                indication = null
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onTrigger { success, msg ->
                    executionStatus = success
                    feedbackMessage = msg
                    scope.launch {
                        delay(1200)
                        executionStatus = null
                        feedbackMessage = null
                    }
                }
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(tileBaseColor.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = iconVector,
                    contentDescription = tile.title,
                    tint = tileBaseColor,
                    modifier = Modifier.size(28.dp)
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = tile.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        color = DeckTextPrimary
                    )
                )

                feedbackMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            color = if (executionStatus == true) DeckSuccess else DeckDanger
                        ),
                        maxLines = 1
                    )
                } ?: run {
                    Text(
                        text = tile.action.replace("audio_", "").replace("app_launch_", "").replace("_", " "),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun MicLevelMeter(
    micLevelProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    val level = micLevelProvider()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Mic Input Level",
                style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary, fontSize = 11.sp)
            )
            Text(
                text = if (level > 0.05f) "Transmitting voice" else "Idle / Silence",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = if (level > 0.05f) DeckSuccess else DeckTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { level },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = if (level > 0.7f) DeckDanger else DeckSuccess,
            trackColor = DeckSurfaceVariant,
        )
    }
}

@Composable
fun AudioTuningSection(
    micLevelProvider: () -> Float,
    micGain: Float,
    onSetMicGain: (Float) -> Unit,
    micSourceMode: MicSourceMode,
    onSetMicSourceMode: (MicSourceMode) -> Unit,
    isNoiseSuppressionEnabled: Boolean,
    onSetNoiseSuppression: (Boolean) -> Unit,
    isEchoCancellationEnabled: Boolean,
    onSetEchoCancellation: (Boolean) -> Unit,
    isNoiseGateEnabled: Boolean,
    onSetNoiseGate: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var showAudioTuning by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        MicLevelMeter(micLevelProvider = micLevelProvider)

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val gainPercent = (micGain * 100).toInt()
            val dbValue = 20 * Math.log10(micGain.toDouble().coerceAtLeast(0.01))
            val dbFormatted = String.format(java.util.Locale.US, "%.1f", dbValue)
            Text(
                text = "Volume Boost",
                style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary, fontSize = 11.sp)
            )
            Text(
                text = "$gainPercent% (${if (dbValue >= 0) "+" else ""}$dbFormatted dB)",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = DeckAccent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
        }
        Slider(
            value = micGain,
            onValueChange = onSetMicGain,
            valueRange = 0.5f..3.0f,
            steps = 24,
            colors = SliderDefaults.colors(
                thumbColor = DeckAccent,
                activeTrackColor = DeckAccent,
                inactiveTrackColor = DeckSurfaceVariant
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
        )

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable { showAudioTuning = !showAudioTuning }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Tune,
                    contentDescription = null,
                    tint = DeckAccent,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Audio Tuning & DSP Settings",
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = DeckAccent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
            }
            Text(
                text = if (showAudioTuning) "▲ Hide" else "▼ Show",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = DeckTextSecondary,
                    fontSize = 11.sp
                )
            )
        }

        if (showAudioTuning) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = DeckSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "Mic Pickup Mode",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = DeckTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isFarField = micSourceMode == MicSourceMode.CAMCORDER
                        FilterChip(
                            selected = isFarField,
                            onClick = { onSetMicSourceMode(MicSourceMode.CAMCORDER) },
                            label = { Text("Desk (Far-Field)", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = DeckAccent.copy(alpha = 0.25f),
                                selectedLabelColor = DeckAccent
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !isFarField,
                            onClick = { onSetMicSourceMode(MicSourceMode.MIC) },
                            label = { Text("Handset (Close)", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = DeckAccent.copy(alpha = 0.25f),
                                selectedLabelColor = DeckAccent
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = DeckDarkBg.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Noise Suppression",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                            Text(
                                text = "Hardware DSP filter for fans & hum",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextSecondary,
                                    fontSize = 10.sp
                                )
                            )
                        }
                        Switch(
                            checked = isNoiseSuppressionEnabled,
                            onCheckedChange = onSetNoiseSuppression,
                            modifier = Modifier.scale(0.8f)
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Echo Cancellation (AEC)",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                            Text(
                                text = "Removes desktop speaker reflections",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextSecondary,
                                    fontSize = 10.sp
                                )
                            )
                        }
                        Switch(
                            checked = isEchoCancellationEnabled,
                            onCheckedChange = onSetEchoCancellation,
                            modifier = Modifier.scale(0.8f)
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Spectral Noise Gate",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                            Text(
                                text = "Smoothly cuts silence below room floor",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextSecondary,
                                    fontSize = 10.sp
                                )
                            )
                        }
                        Switch(
                            checked = isNoiseGateEnabled,
                            onCheckedChange = onSetNoiseGate,
                            modifier = Modifier.scale(0.8f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DiscordVcCard(
    discordState: DiscordVcStateData,
    syncedChunksCount: Int,
    lastSavedRecording: String?,
    micLevelProvider: () -> Float,
    micGain: Float,
    onSetMicGain: (Float) -> Unit,
    micSourceMode: MicSourceMode,
    onSetMicSourceMode: (MicSourceMode) -> Unit,
    isNoiseSuppressionEnabled: Boolean,
    onSetNoiseSuppression: (Boolean) -> Unit,
    isEchoCancellationEnabled: Boolean,
    onSetEchoCancellation: (Boolean) -> Unit,
    isNoiseGateEnabled: Boolean,
    onSetNoiseGate: (Boolean) -> Unit,
    onToggleDiscordRecord: ((Boolean, String) -> Unit) -> Unit,
    onToggleDiscordMic: ((Boolean, String) -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (discordState.isRecording) DeckDanger else DeckBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (discordState.inVc) DeckSuccess else DeckWarning)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (discordState.inVc) "Discord Voice Active" else "Discord VC ended",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    if (discordState.isRecording) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = DeckDanger.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "REC VC",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = DeckDanger,
                                    fontWeight = FontWeight.Bold
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (discordState.isMicActive) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = DeckSuccess.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "MIC ON",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = DeckSuccess,
                                    fontWeight = FontWeight.Bold
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            discordState.channelTitle?.let { title ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = DeckTextSecondary,
                        fontSize = 12.sp
                    ),
                    maxLines = 1
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Record VC Button
                Button(
                    onClick = { onToggleDiscordRecord { _, _ -> } },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (discordState.isRecording) DeckDanger else DeckSurfaceVariant,
                        contentColor = if (discordState.isRecording) M3OnError else DeckDanger
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Default.FiberManualRecord,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (discordState.isRecording) "Stop Rec (${syncedChunksCount * 10}s)" else "Record VC",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }

                // Phone Mic Button
                Button(
                    onClick = { onToggleDiscordMic { _, _ -> } },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (discordState.isMicActive) DeckSuccess else DeckSurfaceVariant,
                        contentColor = if (discordState.isMicActive) M3OnSuccess else DeckSuccess
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Default.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (discordState.isMicActive) "Mute Mic" else "Phone Mic",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }

            if (discordState.isMicActive) {
                Spacer(modifier = Modifier.height(10.dp))
                AudioTuningSection(
                    micLevelProvider = micLevelProvider,
                    micGain = micGain,
                    onSetMicGain = onSetMicGain,
                    micSourceMode = micSourceMode,
                    onSetMicSourceMode = onSetMicSourceMode,
                    isNoiseSuppressionEnabled = isNoiseSuppressionEnabled,
                    onSetNoiseSuppression = onSetNoiseSuppression,
                    isEchoCancellationEnabled = isEchoCancellationEnabled,
                    onSetEchoCancellation = onSetEchoCancellation,
                    isNoiseGateEnabled = isNoiseGateEnabled,
                    onSetNoiseGate = onSetNoiseGate
                )
            }

            if (discordState.isRecording) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(DeckDanger)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Streaming 10s audio segments to phone • $syncedChunksCount synced",
                        style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary, fontSize = 11.sp)
                    )
                }
            }

            if (lastSavedRecording != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = DeckSuccess.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, DeckSuccess.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.AudioFile,
                            contentDescription = null,
                            tint = DeckSuccess,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = lastSavedRecording,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = DeckSuccess,
                                fontWeight = FontWeight.Medium,
                                fontSize = 11.sp
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ObsStudioCard(
    obsState: ObsStateData,
    onSetObsScene: (String, (Boolean, String) -> Unit) -> Unit,
    onToggleObsRecord: ((Boolean, String) -> Unit) -> Unit,
    onToggleObsVirtualCam: ((Boolean, String) -> Unit) -> Unit,
    onToggleObsWindow: ((Boolean, String) -> Unit) -> Unit,
    onToggleObsSource: (String, Long, Boolean, (Boolean, String) -> Unit) -> Unit,
    onShowSnackbar: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var pendingObsScene by remember { mutableStateOf<String?>(null) }
    if (obsState.currentScene == pendingObsScene) {
        pendingObsScene = null
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (obsState.isRecording) DeckDanger else DeckBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (obsState.isRecording) DeckDanger else DeckAccent)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "OBS Studio",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    if (obsState.isRecording) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = DeckDanger.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "REC",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = DeckDanger,
                                    fontWeight = FontWeight.Bold
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (obsState.isVirtualCam) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = DeckAccent.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "CAM",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = DeckAccent,
                                    fontWeight = FontWeight.Bold
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                IconButton(
                    onClick = { onToggleObsWindow { _, _ -> } },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "Focus OBS Window",
                        tint = DeckTextSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { onToggleObsRecord { _, _ -> } },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (obsState.isRecording) DeckDanger else DeckSurfaceVariant,
                        contentColor = if (obsState.isRecording) M3OnError else DeckDanger
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Default.FiberManualRecord,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (obsState.isRecording) "Stop Rec" else "Record",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }

                Button(
                    onClick = { onToggleObsVirtualCam { _, _ -> } },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (obsState.isVirtualCam) DeckAccent else DeckSurfaceVariant,
                        contentColor = if (obsState.isVirtualCam) M3OnPrimary else DeckAccent
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Default.Videocam,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (obsState.isVirtualCam) "Stop Cam" else "Virtual Cam",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }

            if (obsState.scenes.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Scenes",
                    style = MaterialTheme.typography.labelSmall.copy(color = DeckTextSecondary, fontWeight = FontWeight.SemiBold)
                )
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(obsState.scenes) { scene ->
                        val isSelected = scene == (pendingObsScene ?: obsState.currentScene)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) DeckAccent else DeckSurfaceVariant,
                            border = BorderStroke(1.dp, if (isSelected) DeckAccent else DeckBorder),
                            modifier = Modifier.clickable {
                                pendingObsScene = scene
                                onSetObsScene(scene) { success, msg ->
                                    if (!success) {
                                        pendingObsScene = null
                                        onShowSnackbar("OBS: $msg")
                                    }
                                }
                            }
                        ) {
                            Text(
                                text = scene,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = if (isSelected) M3OnPrimary else DeckTextPrimary,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                ),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            if (obsState.sources.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Sources",
                    style = MaterialTheme.typography.labelSmall.copy(color = DeckTextSecondary, fontWeight = FontWeight.SemiBold)
                )
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(obsState.sources, key = { it.id }) { source ->
                        val currentSceneName = obsState.currentScene ?: ""
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (source.enabled) DeckSurfaceVariant else DeckDarkBg,
                            border = BorderStroke(1.dp, if (source.enabled) DeckAccent.copy(alpha = 0.5f) else DeckBorder),
                            modifier = Modifier.clickable {
                                onToggleObsSource(currentSceneName, source.id, !source.enabled) { success, msg ->
                                    if (!success) {
                                        onShowSnackbar("Failed to toggle source: $msg")
                                    }
                                }
                            }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = if (source.enabled) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                    contentDescription = if (source.enabled) "Hide Source" else "Show Source",
                                    tint = if (source.enabled) DeckAccent else DeckTextSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = source.name,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = if (source.enabled) DeckTextPrimary else DeckTextSecondary,
                                        fontWeight = if (source.enabled) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DeckTileGrid(
    tiles: List<DeckTile>,
    onTriggerAction: (String, (Boolean, String) -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
    ) {
        items(tiles, key = { it.id }) { tile ->
            DeckTileButton(
                tile = tile,
                onTrigger = { callback ->
                    onTriggerAction(tile.action, callback)
                }
            )
        }
    }
}

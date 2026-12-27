package dev.desx.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeDown
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import dev.desx.R
import dev.desx.clipboard.ClipboardImageTransfer
import dev.desx.clipboard.SyncedClipboardImage
import dev.desx.connection.ScreenShareAdbPolicy
import dev.desx.model.*
import dev.desx.ui.components.MConnectTopBar
import dev.desx.ui.components.TopBarTrailingAction
import dev.desx.ui.theme.extendedColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ControlTileSpec(
    val label: String,
    val icon: ImageVector,
    val active: Boolean,
    val ariaLabel: String = label,
    val isToggle: Boolean = false,
    val onClick: () -> Unit
)

@Composable
fun ControlScreen(
    connectedHost: String?,
    liveMetrics: SystemMetricsData?,
    isMicActive: Boolean,
    isCameraStreaming: Boolean,
    isScreenShareActive: Boolean,
    isDiscordRecording: Boolean,
    isWirelessAdbConnected: Boolean,
    audioBridgeState: AudioBridgeStateData,
    isProjectionActive: Boolean,
    lastSyncedClipboardText: String?,
    lastSyncedClipboardImage: SyncedClipboardImage?,
    lastSyncedClipboardTimestamp: Long,
    lastSyncedClipboardDirection: String,
    onOpenMenu: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleMic: () -> Unit,
    onToggleCamera: () -> Unit,
    onToggleScreenShare: () -> Unit,
    onToggleRecord: () -> Unit,
    onSendClipboard: () -> Unit,
    onCycleAudioBridge: () -> Unit,
    onRequestProjectionPermission: () -> Unit,
    onToggleWirelessAdb: () -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onToggleMute: () -> Unit,
    onKillProcess: (Long, (Boolean, String) -> Unit) -> Unit,
    screenShareNeedsAdbConfirmation: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    var pendingKillTask by remember { mutableStateOf<ProcessTask?>(null) }
    var killingPid by remember { mutableStateOf<Long?>(null) }
    val killedPids = remember { mutableStateListOf<Long>() }
    // ACONN-04 / AFEAT-01 / AUI-03: starting screen share never mutates Android debugging
    // settings without this explicit confirmation.
    var showScreenShareAdbConfirm by remember { mutableStateOf(false) }

    fun showToast(message: String) {
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    val routeLabel = when (audioBridgeState.activeDirection) {
        "pc_to_phone" -> "PC → phone"
        "phone_to_pc" -> "Phone → PC"
        else -> "Audio off"
    }
    val routeIcon = when (audioBridgeState.activeDirection) {
        "pc_to_phone" -> Icons.Outlined.Devices
        "phone_to_pc" -> Icons.Outlined.Phonelink
        else -> Icons.Outlined.HeadsetOff
    }

    val tiles = listOf(
        ControlTileSpec(
            label = "Mic",
            icon = Icons.Outlined.Mic,
            active = isMicActive,
            isToggle = true,
            onClick = onToggleMic
        ),
        ControlTileSpec(
            label = "Camera",
            icon = Icons.Outlined.Videocam,
            active = isCameraStreaming,
            isToggle = true,
            onClick = onToggleCamera
        ),
        ControlTileSpec(
            label = "Screen",
            icon = Icons.Outlined.PresentToAll,
            active = isScreenShareActive,
            isToggle = true,
            onClick = {
                val action = ScreenShareAdbPolicy.startAction(
                    requiresConfirmation = !isScreenShareActive && screenShareNeedsAdbConfirmation
                )
                if (action == ScreenShareAdbPolicy.StartAction.SHOW_CONFIRMATION) {
                    showScreenShareAdbConfirm = true
                } else {
                    onToggleScreenShare()
                }
            }
        ),
        ControlTileSpec(
            label = "Record",
            icon = Icons.Outlined.RadioButtonChecked,
            active = isDiscordRecording,
            isToggle = true,
            onClick = onToggleRecord
        ),
        ControlTileSpec(
            label = "Clipboard",
            icon = Icons.Outlined.ContentPaste,
            active = false,
            ariaLabel = "Send clipboard",
            onClick = onSendClipboard
        ),
        ControlTileSpec(
            label = routeLabel,
            icon = routeIcon,
            active = audioBridgeState.activeDirection != "off",
            ariaLabel = "Audio routing: $routeLabel",
            isToggle = true,
            onClick = onCycleAudioBridge
        ),
        ControlTileSpec(
            label = "Wireless debug",
            icon = Icons.Outlined.Code,
            active = isWirelessAdbConnected,
            isToggle = true,
            onClick = onToggleWirelessAdb
        ),
        ControlTileSpec(
            label = "Vol up",
            icon = Icons.AutoMirrored.Outlined.VolumeUp,
            active = false,
            onClick = onVolumeUp
        ),
        ControlTileSpec(
            label = "Vol down",
            icon = Icons.AutoMirrored.Outlined.VolumeDown,
            active = false,
            onClick = onVolumeDown
        ),
        ControlTileSpec(
            label = "Mute",
            icon = Icons.AutoMirrored.Outlined.VolumeOff,
            active = false,
            onClick = onToggleMute
        )
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    shape = RoundedCornerShape(12.dp),
                    containerColor = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface
                ) {
                    Text(data.visuals.message, fontSize = 14.sp)
                }
            }
        },
        topBar = {
            MConnectTopBar(
                title = connectedHost?.ifBlank { null } ?: "archlinux",
                onOpenMenu = onOpenMenu,
                trailingAction = TopBarTrailingAction.Disconnect(onClick = onDisconnect)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (audioBridgeState.status == "awaiting_projection" && !isProjectionActive) {
                item(key = "audio_bridge_permission") {
                    AudioBridgePermissionBanner(
                        onAllow = onRequestProjectionPermission
                    )
                }
            }

            item(key = "quick_tiles") {
                QuickControlGridCard(tiles = tiles)
            }

            item(key = "clipboard") {
                ClipboardSummaryCard(
                    text = lastSyncedClipboardText,
                    image = lastSyncedClipboardImage,
                    timestampMs = lastSyncedClipboardTimestamp,
                    direction = lastSyncedClipboardDirection,
                    onCopyText = { clipText ->
                        val mgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        if (mgr != null) {
                            runCatching {
                                mgr.setPrimaryClip(ClipData.newPlainText("MConnect", clipText))
                                showToast("Copied to clipboard")
                            }.onFailure {
                                showToast("Failed to copy clipboard")
                            }
                        }
                    },
                    onCopyImage = { syncedImage ->
                        val mgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        if (mgr != null) {
                            runCatching {
                                mgr.setPrimaryClip(ClipData.newUri(context.contentResolver, "MConnect", syncedImage.uri))
                                showToast("Image copied to clipboard")
                            }.onFailure {
                                showToast("Failed to copy image")
                            }
                        }
                    }
                )
            }

            item(key = "high_ram_tasks") {
                HighRamTasksCard(
                    liveMetrics = liveMetrics,
                    killedPids = killedPids,
                    killingPid = killingPid,
                    onRequestKill = { pendingKillTask = it }
                )
            }
        }
    }

    pendingKillTask?.let { task ->
        ConfirmEndTaskDialog(
            task = task,
            onCancel = { pendingKillTask = null },
            onConfirm = {
                pendingKillTask = null
                killingPid = task.pid
                onKillProcess(task.pid) { success, msg ->
                    killingPid = null
                    if (success) {
                        killedPids.add(task.pid)
                        showToast("${task.name} ended")
                    } else {
                        showToast(msg.ifBlank { "Failed to end ${task.name}" })
                    }
                }
            }
        )
    }

    if (showScreenShareAdbConfirm) {
        AlertDialog(
            onDismissRequest = { showScreenShareAdbConfirm = false },
            title = { Text(text = stringResource(R.string.screen_share_confirm_title)) },
            text = { Text(text = stringResource(R.string.screen_share_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showScreenShareAdbConfirm = false
                    onToggleScreenShare()
                }) {
                    Text(text = stringResource(R.string.screen_share_confirm_enable))
                }
            },
            dismissButton = {
                TextButton(onClick = { showScreenShareAdbConfirm = false }) {
                    Text(text = stringResource(R.string.screen_share_confirm_cancel))
                }
            }
        )
    }
}

@Composable
private fun AudioBridgePermissionBanner(
    onAllow: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.extendedColorScheme.warningContainer,
        border = BorderStroke(1.dp, MaterialTheme.extendedColorScheme.warning.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Headphones,
                contentDescription = null,
                tint = MaterialTheme.extendedColorScheme.warning,
                modifier = Modifier.size(24.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Phone audio permission needed",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.extendedColorScheme.onWarningContainer
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Allow audio capture to stream phone audio to your PC.",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.extendedColorScheme.onWarningContainer.copy(alpha = 0.85f)
                )
            }
            Button(
                onClick = onAllow,
                shape = RoundedCornerShape(22.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.extendedColorScheme.warning,
                    contentColor = MaterialTheme.extendedColorScheme.onWarning
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                modifier = Modifier.height(44.dp)
            ) {
                Text(
                    text = "Allow",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun QuickControlGridCard(tiles: List<ControlTileSpec>) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            tiles.chunked(5).forEach { rowTiles ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowTiles.forEach { tile ->
                        ControlTileButton(
                            tile = tile,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    repeat(5 - rowTiles.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlTileButton(
    tile: ControlTileSpec,
    modifier: Modifier = Modifier
) {
    val cornerRadius by animateDpAsState(
        targetValue = if (tile.active) 18.dp else 28.dp,
        label = "tile_radius"
    )
    val bgColor = if (tile.active) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fgColor = if (tile.active) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = tile.onClick)
            .semantics {
                contentDescription = tile.ariaLabel
                if (tile.isToggle) {
                    stateDescription = if (tile.active) "On" else "Off"
                }
            }
            .padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(cornerRadius))
                .background(bgColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = tile.icon,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(26.dp)
            )
        }
        Text(
            text = tile.label,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ClipboardSummaryCard(
    text: String?,
    image: SyncedClipboardImage?,
    timestampMs: Long,
    direction: String,
    onCopyText: (String) -> Unit,
    onCopyImage: (SyncedClipboardImage) -> Unit
) {
    val context = LocalContext.current
    var thumbnail by remember(image?.uri, image?.sha256) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(image?.uri, image?.sha256) {
        thumbnail = if (image != null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(image.uri)?.use {
                        BitmapFactory.decodeStream(it, null, bounds)
                    }
                    var sample = 1
                    while (bounds.outWidth / sample > 240 || bounds.outHeight / sample > 240) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    context.contentResolver.openInputStream(image.uri)?.use {
                        BitmapFactory.decodeStream(it, null, opts)
                    }
                }.getOrNull()
            }
        } else {
            null
        }
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Clipboard",
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )

            if (image != null) {
                val label = ClipboardImageTransfer.formatImageLabel(image.mime, image.sizeBytes)
                Surface(
                    onClick = { onCopyImage(image) },
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .semantics { contentDescription = "Copy image $label" }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val bmp = thumbnail
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                        } else {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Image,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = label,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = V2Formatters.formatClipboardSource(direction, timestampMs),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else if (!text.isNullOrEmpty()) {
                Surface(
                    onClick = { onCopyText(text) },
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .semantics { contentDescription = "Copy $text" }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = text,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = V2Formatters.formatClipboardSource(direction, timestampMs),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                        Icon(
                            imageVector = Icons.Outlined.ContentCopy,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = "No synced clipboard items yet",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HighRamTasksCard(
    liveMetrics: SystemMetricsData?,
    killedPids: List<Long>,
    killingPid: Long?,
    onRequestKill: (ProcessTask) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "High RAM tasks",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (liveMetrics != null && liveMetrics.ramTotalMb > 0L) {
                    Text(
                        text = "${V2Formatters.formatMemoryMb(liveMetrics.ramUsedMb)} / ${V2Formatters.formatMemoryTotalGb(liveMetrics.ramTotalMb)}",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val tasks = remember(liveMetrics, killedPids.size) {
                liveMetrics?.tasks?.filterNot { it.pid in killedPids }.orEmpty()
            }
            val maxRss = remember(tasks) {
                tasks.maxOfOrNull { it.rssMb }?.coerceAtLeast(1L) ?: 1L
            }

            if (liveMetrics == null) {
                Text(
                    text = "Waiting for host metrics…",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else if (tasks.isEmpty()) {
                Text(
                    text = "No high RAM tasks reported",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                tasks.forEach { task ->
                    val fraction = (task.rssMb.toFloat() / maxRss.toFloat()).coerceIn(0.04f, 1f)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = task.name,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = V2Formatters.formatMemoryMb(task.rssMb),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(MaterialTheme.colorScheme.primary)
                                    )
                                }
                                Text(
                                    text = "PID ${task.pid}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Button(
                                onClick = { onRequestKill(task) },
                                enabled = killingPid != task.pid,
                                shape = RoundedCornerShape(22.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                modifier = Modifier
                                    .height(44.dp)
                                    .widthIn(min = 64.dp)
                                    .semantics { contentDescription = "End ${task.name}" }
                            ) {
                                if (killingPid == task.pid) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                } else {
                                    Text(
                                        text = "End",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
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

@Composable
private fun ConfirmEndTaskDialog(
    task: ProcessTask,
    onCancel: () -> Unit,
    onConfirm: () -> Unit
) {
    Dialog(onDismissRequest = onCancel) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Text(
                    text = "End ${task.name}?",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "PID ${task.pid} is using ${V2Formatters.formatMemoryMb(task.rssMb)}. Unsaved work may be lost.",
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onCancel,
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier.height(44.dp)
                    ) {
                        Text(
                            text = "Cancel",
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Button(
                        onClick = onConfirm,
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
                        modifier = Modifier.height(44.dp)
                    ) {
                        Text(
                            text = "End task",
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

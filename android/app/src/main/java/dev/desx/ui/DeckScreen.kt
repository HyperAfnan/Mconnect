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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeckScreen(
    connectedHost: String?,
    connectionStatus: ConnectionStatus,
    liveMetrics: SystemMetricsData?,
    tiles: List<DeckTile>,
    onTriggerAction: (String, (Boolean, String) -> Unit) -> Unit,
    onDisconnect: () -> Unit
) {
    Scaffold(
        topBar = {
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
                            modifier = Modifier.padding(end = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "RAM ${metrics.ramPercent}%",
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
        },
        containerColor = DeckDarkBg
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
        ) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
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
        "volume_off" -> Icons.Default.VolumeOff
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

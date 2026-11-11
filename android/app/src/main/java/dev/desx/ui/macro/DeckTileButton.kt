package dev.desx.ui.macro

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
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
import dev.desx.model.DeckTile
import dev.desx.ui.theme.extendedColorScheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    val normalBorder = MaterialTheme.colorScheme.outlineVariant
    val pressedBorder = MaterialTheme.colorScheme.primary
    val successBorder = MaterialTheme.extendedColorScheme.success
    val errorBorder = MaterialTheme.colorScheme.error

    val borderColor by animateColorAsState(
        targetValue = when (executionStatus) {
            true -> successBorder
            false -> errorBorder
            null -> if (isPressed) pressedBorder else normalBorder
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

    val defaultTileColor = MaterialTheme.colorScheme.primary
    val tileBaseColor = runCatching { Color(android.graphics.Color.parseColor(tile.colorHex)) }.getOrDefault(defaultTileColor)

    OutlinedCard(
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, borderColor),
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
                    .clip(MaterialTheme.shapes.medium)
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
                        color = MaterialTheme.colorScheme.onSurface
                    )
                )

                feedbackMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = if (executionStatus == true) MaterialTheme.extendedColorScheme.success else MaterialTheme.colorScheme.error
                        ),
                        maxLines = 1
                    )
                } ?: run {
                    Text(
                        text = tile.action.replace("audio_", "").replace("app_launch_", "").replace("_", " "),
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

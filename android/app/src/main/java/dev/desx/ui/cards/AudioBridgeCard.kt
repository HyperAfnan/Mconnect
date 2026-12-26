package dev.desx.ui.cards

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.desx.model.AudioBridgeStateData
import dev.desx.model.HeadsetInfoData
import dev.desx.ui.theme.extendedColorScheme

@Composable
fun AudioBridgeCard(
    bridgeState: AudioBridgeStateData,
    isProjectionActive: Boolean,
    isHostConnected: Boolean,
    onSelectDirection: (String) -> Unit,
    onToggleAutoBridge: (Boolean) -> Unit,
    onToggleMutePcSpeakers: (Boolean) -> Unit,
    onRequestProjectionPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isStreaming = bridgeState.activeDirection != "off"
    val borderColor = when {
        isStreaming -> MaterialTheme.colorScheme.primary
        bridgeState.status == "awaiting_projection" -> MaterialTheme.extendedColorScheme.warning
        else -> MaterialTheme.colorScheme.outlineVariant
    }

    OutlinedCard(
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Headphones,
                        contentDescription = "Wireless Audio Bridge",
                        tint = if (isStreaming) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Wireless Audio Bridge",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                val (bg, fg, dot, label) = when {
                    bridgeState.activeDirection == "pc_to_phone" -> Quad(
                        MaterialTheme.extendedColorScheme.successContainer,
                        MaterialTheme.extendedColorScheme.onSuccessContainer,
                        MaterialTheme.extendedColorScheme.success,
                        "PC → Phone"
                    )
                    bridgeState.activeDirection == "phone_to_pc" -> Quad(
                        MaterialTheme.extendedColorScheme.successContainer,
                        MaterialTheme.extendedColorScheme.onSuccessContainer,
                        MaterialTheme.extendedColorScheme.success,
                        "Phone → PC"
                    )
                    bridgeState.status == "awaiting_projection" -> Quad(
                        MaterialTheme.extendedColorScheme.warningContainer,
                        MaterialTheme.extendedColorScheme.onWarningContainer,
                        MaterialTheme.extendedColorScheme.warning,
                        "Needs Permission"
                    )
                    else -> Quad(
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.onSurfaceVariant,
                        MaterialTheme.colorScheme.outline,
                        "Idle"
                    )
                }

                Surface(shape = MaterialTheme.shapes.small, color = bg) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(dot))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = fg,
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Side-by-side live headset pills
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HeadsetStatusPill(
                    title = "PC Headset",
                    info = bridgeState.pcHeadset,
                    modifier = Modifier.weight(1f)
                )
                HeadsetStatusPill(
                    title = "Phone Headset",
                    info = bridgeState.phoneHeadset,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 3-way direction selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val choices = listOf(
                    "off" to "Off",
                    "pc_to_phone" to "PC → Phone",
                    "phone_to_pc" to "Phone → PC"
                )
                choices.forEach { (dir, text) ->
                    val selected = bridgeState.activeDirection == dir
                    if (selected) {
                        Button(
                            onClick = { onSelectDirection(dir) },
                            enabled = isHostConnected,
                            shape = MaterialTheme.shapes.small,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                if (dir == "phone_to_pc" && !isProjectionActive) {
                                    onRequestProjectionPermission()
                                } else {
                                    onSelectDirection(dir)
                                }
                            },
                            enabled = isHostConnected,
                            shape = MaterialTheme.shapes.small,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
            }

            if (bridgeState.status == "awaiting_projection" && !isProjectionActive) {
                Spacer(modifier = Modifier.height(10.dp))
                FilledTonalButton(
                    onClick = onRequestProjectionPermission,
                    enabled = isHostConnected,
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        "Allow Phone Audio Capture (for PC headset)",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!bridgeState.error.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = bridgeState.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleAutoBridge(!bridgeState.autoEnabled) }
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-Bridge by Headset",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Streams to whichever device has earphones",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = bridgeState.autoEnabled,
                    onCheckedChange = onToggleAutoBridge
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleMutePcSpeakers(!bridgeState.mutePcSpeakers) }
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Mute PC Speakers",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Silences PC output during PC → Phone",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = bridgeState.mutePcSpeakers,
                    onCheckedChange = onToggleMutePcSpeakers
                )
            }
        }
    }
}

@Composable
private fun HeadsetStatusPill(
    title: String,
    info: HeadsetInfoData,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            Text(
                text = if (info.connected) {
                    info.deviceName?.takeIf { it.isNotBlank() } ?: info.deviceType.replaceFirstChar { it.uppercase() }
                } else {
                    "None"
                },
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (info.connected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

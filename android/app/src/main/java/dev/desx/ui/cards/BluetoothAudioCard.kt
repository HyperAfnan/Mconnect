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
import androidx.compose.ui.unit.dp
import dev.desx.model.AudioRoutingStateData
import dev.desx.ui.theme.extendedColorScheme

@Composable
fun BluetoothAudioCard(
    audioRoutingState: AudioRoutingStateData,
    onToggleAutoRoute: () -> Unit,
    onRouteNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor = if (audioRoutingState.isActiveOutput) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    OutlinedCard(
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header Row: Bluetooth icon + Title + Status Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val headerTitle = when (audioRoutingState.deviceType) {
                        "bluetooth" -> "Bluetooth Audio"
                        "wired" -> "Wired Headphones"
                        "usb" -> "USB Audio"
                        else -> if (audioRoutingState.isConnected) "Audio Output" else "Auto Audio Routing"
                    }
                    Icon(
                        imageVector = Icons.Filled.Headphones,
                        contentDescription = headerTitle,
                        tint = if (audioRoutingState.isActiveOutput) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = headerTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                // Status Badge using M3 tonal container tokens
                val (badgeBg, badgeText, statusDot) = when {
                    audioRoutingState.isActiveOutput -> Triple(
                        MaterialTheme.extendedColorScheme.successContainer,
                        MaterialTheme.extendedColorScheme.onSuccessContainer,
                        MaterialTheme.extendedColorScheme.success
                    )
                    audioRoutingState.isConnected -> Triple(
                        MaterialTheme.extendedColorScheme.warningContainer,
                        MaterialTheme.extendedColorScheme.onWarningContainer,
                        MaterialTheme.extendedColorScheme.warning
                    )
                    else -> Triple(
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.onSurfaceVariant,
                        MaterialTheme.colorScheme.outline
                    )
                }

                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = badgeBg
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(statusDot)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                audioRoutingState.isActiveOutput -> "Active Output"
                                audioRoutingState.isConnected -> "Connected"
                                else -> "Disconnected"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = badgeText
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Device Name & Status description
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = audioRoutingState.deviceName ?: "No headphones detected",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val devTypeLabel = when (audioRoutingState.deviceType) {
                        "bluetooth" -> "Bluetooth"
                        "wired" -> "Wired Headphones"
                        "usb" -> "USB Audio"
                        else -> "headphone device"
                    }
                    val eventDriven = audioRoutingState.checkIntervalSecs <= 0
                    Text(
                        text = if (audioRoutingState.isActiveOutput) {
                            if (eventDriven) {
                                "Output routed to $devTypeLabel (event-driven)"
                            } else {
                                "Output routed to $devTypeLabel (checks every ${audioRoutingState.checkIntervalSecs}s)"
                            }
                        } else if (audioRoutingState.isConnected) {
                            if (eventDriven) {
                                "Output not routed to $devTypeLabel (event-driven)"
                            } else {
                                "Output not routed to $devTypeLabel (checks every ${audioRoutingState.checkIntervalSecs}s)"
                            }
                        } else {
                            if (eventDriven) {
                                "Listens for Bluetooth or Wired headphones (event-driven)"
                            } else {
                                "Scans every ${audioRoutingState.checkIntervalSecs}s for Bluetooth or Wired headphones"
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (audioRoutingState.isConnected && !audioRoutingState.isActiveOutput) {
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = onRouteNow,
                        shape = MaterialTheme.shapes.small,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text("Route Now", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Auto-Route Toggle Row
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleAutoRoute() },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto Audio Routing",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (audioRoutingState.enabled) "Automatically switches output on connection" else "Auto-switching disabled (manual mode)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Switch(
                    checked = audioRoutingState.enabled,
                    onCheckedChange = { onToggleAutoRoute() }
                )
            }
        }
    }
}

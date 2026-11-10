package dev.desx.ui.cards

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import dev.desx.ui.theme.*

@Composable
fun BluetoothAudioCard(
    audioRoutingState: AudioRoutingStateData,
    onToggleAutoRoute: () -> Unit,
    onRouteNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (audioRoutingState.isActiveOutput) DeckAccent else DeckBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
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
                        tint = if (audioRoutingState.isActiveOutput) DeckAccent else DeckTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = headerTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = DeckTextPrimary
                    )
                }

                // Status Badge
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = when {
                        audioRoutingState.isActiveOutput -> DeckSuccess.copy(alpha = 0.15f)
                        audioRoutingState.isConnected -> DeckWarning.copy(alpha = 0.15f)
                        else -> DeckSurfaceVariant
                    },
                    border = BorderStroke(
                        1.dp,
                        when {
                            audioRoutingState.isActiveOutput -> DeckSuccess.copy(alpha = 0.4f)
                            audioRoutingState.isConnected -> DeckWarning.copy(alpha = 0.4f)
                            else -> DeckBorder
                        }
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        audioRoutingState.isActiveOutput -> DeckSuccess
                                        audioRoutingState.isConnected -> DeckWarning
                                        else -> DeckTextSecondary
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                audioRoutingState.isActiveOutput -> "Active Output"
                                audioRoutingState.isConnected -> "Connected"
                                else -> "Disconnected"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = when {
                                audioRoutingState.isActiveOutput -> DeckSuccess
                                audioRoutingState.isConnected -> DeckWarning
                                else -> DeckTextSecondary
                            }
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
                        color = DeckTextPrimary,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val devTypeLabel = when (audioRoutingState.deviceType) {
                        "bluetooth" -> "Bluetooth"
                        "wired" -> "Wired Headphones"
                        "usb" -> "USB Audio"
                        else -> "headphone device"
                    }
                    Text(
                        text = if (audioRoutingState.isActiveOutput) {
                            "Output routed to $devTypeLabel (checks every ${audioRoutingState.checkIntervalSecs}s)"
                        } else if (audioRoutingState.isConnected) {
                            "Output not routed to $devTypeLabel (checks every ${audioRoutingState.checkIntervalSecs}s)"
                        } else {
                            "Scans every ${audioRoutingState.checkIntervalSecs}s for Bluetooth or Wired headphones"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = DeckTextSecondary
                    )
                }

                if (audioRoutingState.isConnected && !audioRoutingState.isActiveOutput) {
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = onRouteNow,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = DeckAccent.copy(alpha = 0.15f),
                            contentColor = DeckAccent
                        ),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text("Route Now", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Auto-Route Toggle Row
            HorizontalDivider(color = DeckBorder.copy(alpha = 0.6f), thickness = 0.5.dp)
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
                        color = DeckTextPrimary
                    )
                    Text(
                        text = if (audioRoutingState.enabled) "Automatically switches output on connection" else "Auto-switching disabled (manual mode)",
                        style = MaterialTheme.typography.labelSmall,
                        color = DeckTextSecondary
                    )
                }

                Switch(
                    checked = audioRoutingState.enabled,
                    onCheckedChange = { onToggleAutoRoute() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = M3OnPrimary,
                        checkedTrackColor = DeckAccent,
                        uncheckedThumbColor = DeckTextSecondary,
                        uncheckedTrackColor = DeckSurfaceVariant
                    )
                )
            }
        }
    }
}

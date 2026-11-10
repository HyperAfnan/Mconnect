package dev.desx.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.connection.ConnectionStatus
import dev.desx.model.SystemMetricsData
import dev.desx.ui.theme.*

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

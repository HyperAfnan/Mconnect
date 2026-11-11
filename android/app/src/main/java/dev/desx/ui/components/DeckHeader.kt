package dev.desx.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.desx.connection.ConnectionStatus
import dev.desx.model.SystemMetricsData
import dev.desx.ui.theme.extendedColorScheme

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
                    val statusDotColor = when (connectionStatus) {
                        ConnectionStatus.CONNECTED -> MaterialTheme.extendedColorScheme.success
                        ConnectionStatus.RECONNECTING, ConnectionStatus.CONNECTING -> MaterialTheme.extendedColorScheme.warning
                        else -> MaterialTheme.colorScheme.error
                    }
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(statusDotColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = connectedHost ?: "Arch Linux",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
                Text(
                    text = when (connectionStatus) {
                        ConnectionStatus.CONNECTED -> "Deck Active • WebSocket Ready"
                        ConnectionStatus.RECONNECTING -> "Reconnecting..."
                        else -> "Connecting..."
                    },
                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                )
            }
        },
        actions = {
            liveMetrics?.let { metrics ->
                val ramBadgeBg = if (metrics.highMemoryWarning) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                }
                val ramBadgeText = if (metrics.highMemoryWarning) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.primary
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = ramBadgeBg,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .clip(MaterialTheme.shapes.small)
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
                Text(
                    text = "Disconnect",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background
        )
    )
}

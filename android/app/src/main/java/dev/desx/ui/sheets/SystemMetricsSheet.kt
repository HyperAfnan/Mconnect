package dev.desx.ui.sheets

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.model.SystemMetricsData
import dev.desx.ui.theme.*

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

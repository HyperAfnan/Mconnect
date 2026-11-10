package dev.desx.ui.cards

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.ui.theme.*

@Composable
fun NotificationSyncCard(
    isMasterEnabled: Boolean,
    isPermissionGranted: Boolean,
    blockedCount: Int,
    onToggleMaster: (Boolean) -> Unit,
    onOpenFilterSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        border = BorderStroke(1.dp, if (!isPermissionGranted) DeckWarning.copy(alpha = 0.5f) else DeckSurfaceVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (isMasterEnabled) Icons.Default.Notifications else Icons.Default.NotificationsOff,
                        contentDescription = "Notification Sync",
                        tint = if (!isPermissionGranted) DeckWarning else if (isMasterEnabled) DeckSuccess else DeckTextSecondary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Notification Sync",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = DeckTextPrimary
                            )
                        )
                        Text(
                            text = when {
                                !isPermissionGranted -> "Permission required (tap filters)"
                                !isMasterEnabled -> "Sync paused"
                                blockedCount > 0 -> "Active • $blockedCount apps muted"
                                else -> "Active • All apps forwarded"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 11.sp,
                                color = if (!isPermissionGranted) DeckWarning else if (isMasterEnabled) DeckSuccess else DeckTextSecondary
                            )
                        )
                    }
                }

                Switch(
                    checked = isMasterEnabled,
                    onCheckedChange = onToggleMaster,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = DeckTextPrimary,
                        checkedTrackColor = DeckAccent,
                        uncheckedThumbColor = DeckTextSecondary,
                        uncheckedTrackColor = DeckSurfaceVariant
                    )
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = onOpenFilterSheet,
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = DeckAccent),
                    border = BorderStroke(1.dp, DeckAccent.copy(alpha = 0.6f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Configure Filters", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

package dev.desx.ui.cards

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.desx.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ClipboardControlCard(
    isSyncEnabled: Boolean,
    lastSyncedText: String?,
    lastSyncTimestamp: Long,
    lastSyncDirection: String,
    isConnected: Boolean,
    onToggleSync: () -> Unit,
    onPushClipboard: () -> Unit,
    onPullClipboard: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (isSyncEnabled && isConnected) DeckAccent else DeckBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Header Row: Clipboard icon + Title + Status Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.ContentPaste,
                        contentDescription = "Clipboard Sync",
                        tint = if (isSyncEnabled && isConnected) DeckAccent else DeckTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Clipboard Sync",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = DeckTextPrimary
                    )
                }

                // Status Badge
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = when {
                        !isConnected -> DeckSurfaceVariant
                        isSyncEnabled -> DeckSuccess.copy(alpha = 0.15f)
                        else -> DeckWarning.copy(alpha = 0.15f)
                    },
                    border = BorderStroke(
                        1.dp,
                        when {
                            !isConnected -> DeckBorder
                            isSyncEnabled -> DeckSuccess.copy(alpha = 0.4f)
                            else -> DeckWarning.copy(alpha = 0.4f)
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
                                        !isConnected -> DeckTextSecondary
                                        isSyncEnabled -> DeckSuccess
                                        else -> DeckWarning
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                !isConnected -> "Disconnected"
                                isSyncEnabled -> "Active • Synced"
                                else -> "Paused"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = when {
                                !isConnected -> DeckTextSecondary
                                isSyncEnabled -> DeckSuccess
                                else -> DeckWarning
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Middle Row: Snippet preview & Auto-Sync Toggle Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (!lastSyncedText.isNullOrEmpty()) {
                        val preview = lastSyncedText.trim().replace("\n", " ")
                        val formattedTime = if (lastSyncTimestamp > 0) {
                            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(lastSyncTimestamp))
                        } else ""

                        val directionLabel = when (lastSyncDirection) {
                            "desktop" -> "From Linux"
                            "phone" -> "From Phone"
                            else -> "Synced"
                        }

                        Text(
                            text = "\"$preview\"",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = DeckTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "$directionLabel • $formattedTime (${lastSyncedText.length} chars)",
                            style = MaterialTheme.typography.bodySmall,
                            color = DeckTextSecondary
                        )
                    } else {
                        Text(
                            text = "Auto-syncs clipboard between desktop and phone",
                            style = MaterialTheme.typography.bodyMedium,
                            color = DeckTextSecondary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Copies on either device mirror automatically",
                            style = MaterialTheme.typography.bodySmall,
                            color = DeckTextSecondary.copy(alpha = 0.7f)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Switch(
                    checked = isSyncEnabled && isConnected,
                    onCheckedChange = { onToggleSync() },
                    enabled = isConnected,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = M3OnPrimary,
                        checkedTrackColor = DeckAccent,
                        uncheckedThumbColor = DeckTextSecondary,
                        uncheckedTrackColor = DeckSurfaceVariant
                    )
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Action Buttons Row: Manual Push and Pull
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onPushClipboard,
                    enabled = isConnected,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DeckAccent.copy(alpha = 0.2f),
                        contentColor = DeckAccent,
                        disabledContainerColor = DeckSurfaceVariant,
                        disabledContentColor = DeckTextSecondary.copy(alpha = 0.4f)
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ArrowUpward,
                        contentDescription = "Push",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Push to Desktop",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                }

                FilledTonalButton(
                    onClick = onPullClipboard,
                    enabled = isConnected,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = DeckSurfaceVariant,
                        contentColor = DeckTextPrimary,
                        disabledContainerColor = DeckSurfaceVariant,
                        disabledContentColor = DeckTextSecondary.copy(alpha = 0.4f)
                    ),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ArrowDownward,
                        contentDescription = "Pull",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Pull from Desktop",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }
        }
    }
}

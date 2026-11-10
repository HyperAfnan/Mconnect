package dev.desx.ui.cards

import androidx.camera.core.CameraSelector
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.desx.model.CameraStateData
import dev.desx.ui.theme.*

@Composable
fun CameraControlCard(
    cameraState: CameraStateData,
    isStreaming: Boolean,
    isTorchEnabled: Boolean,
    lensFacing: Int,
    zoomRatio: Float,
    cameraError: String?,
    onToggleCamera: () -> Unit,
    onToggleTorch: () -> Unit,
    onSwitchLens: () -> Unit,
    onSetZoom: (Float) -> Unit,
    onEnterBlackoutMode: () -> Unit,
    onClearError: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (isStreaming) DeckAccent else DeckBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Header: Camera Icon + Title + Status Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (isStreaming) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
                        contentDescription = "Virtual Camera",
                        tint = if (isStreaming) DeckAccent else DeckTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Virtual Camera",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = DeckTextPrimary
                    )
                }

                // Status pill
                val (badgeColor, textColor, text) = when {
                    isStreaming -> Triple(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                        MaterialTheme.colorScheme.primary,
                        "LIVE (1080p30)"
                    )
                    cameraState.isActive -> Triple(
                        M3Warning.copy(alpha = 0.2f),
                        M3Warning,
                        "READY"
                    )
                    else -> Triple(
                        DeckBorder.copy(alpha = 0.3f),
                        DeckTextSecondary,
                        "STANDBY"
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(badgeColor)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(textColor)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = textColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Subtitle info
            Text(
                text = if (isStreaming) {
                    "Broadcasting to ${cameraState.v4l2Device} on Arch Linux"
                } else {
                    "Stream phone camera as /dev/video10 for Discord, Meet, OBS"
                },
                style = MaterialTheme.typography.bodySmall,
                color = DeckTextSecondary
            )

            // Camera error banner if any
            if (cameraError != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = cameraError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onClearError,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Dismiss",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Main Actions Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onToggleCamera,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isStreaming) MaterialTheme.colorScheme.error else DeckAccent,
                        contentColor = if (isStreaming) MaterialTheme.colorScheme.onError else DeckDarkBg
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (isStreaming) Icons.Filled.VideocamOff else Icons.Filled.Videocam,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isStreaming) "Stop Camera" else "Start Camera",
                        fontWeight = FontWeight.Bold
                    )
                }

                if (isStreaming) {
                    // Lens Flip Button
                    IconButton(
                        onClick = onSwitchLens,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = DeckSurfaceVariant,
                            contentColor = DeckTextPrimary
                        ),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Cameraswitch,
                            contentDescription = "Switch Lens (Back/Front)",
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // Torch Toggle Button
                    IconButton(
                        onClick = onToggleTorch,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = if (isTorchEnabled) DeckAccent.copy(alpha = 0.2f) else DeckSurfaceVariant,
                            contentColor = if (isTorchEnabled) DeckAccent else DeckTextPrimary
                        ),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Icon(
                            imageVector = if (isTorchEnabled) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                            contentDescription = "Torch Fill Light",
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    // OLED Blackout Studio Mode Button
                    IconButton(
                        onClick = onEnterBlackoutMode,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = DeckSurfaceVariant,
                            contentColor = DeckTextPrimary
                        ),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DarkMode,
                            contentDescription = "OLED Blackout Mode",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Zoom slider if streaming
            if (isStreaming) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Zoom",
                        style = MaterialTheme.typography.labelSmall,
                        color = DeckTextSecondary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Slider(
                        value = zoomRatio,
                        onValueChange = onSetZoom,
                        valueRange = 1.0f..4.0f,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = String.format("%.1fx", zoomRatio),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = DeckTextPrimary
                    )
                }
            }
        }
    }
}

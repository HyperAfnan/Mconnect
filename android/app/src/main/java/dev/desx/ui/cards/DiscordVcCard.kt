package dev.desx.ui.cards

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.desx.audio.MicSourceMode
import dev.desx.model.DiscordVcStateData
import dev.desx.ui.audio.AudioTuningSection
import dev.desx.ui.theme.extendedColorScheme

@Composable
fun DiscordVcCard(
    discordState: DiscordVcStateData,
    syncedChunksCount: Int,
    lastSavedRecording: String?,
    micLevelProvider: () -> Float,
    micGain: Float,
    onSetMicGain: (Float) -> Unit,
    micSourceMode: MicSourceMode,
    onSetMicSourceMode: (MicSourceMode) -> Unit,
    isNoiseSuppressionEnabled: Boolean,
    onSetNoiseSuppression: (Boolean) -> Unit,
    isEchoCancellationEnabled: Boolean,
    onSetEchoCancellation: (Boolean) -> Unit,
    isNoiseGateEnabled: Boolean,
    onSetNoiseGate: (Boolean) -> Unit,
    onToggleDiscordRecord: ((Boolean, String) -> Unit) -> Unit,
    onToggleDiscordMic: ((Boolean, String) -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    val borderColor = if (discordState.isRecording) {
        MaterialTheme.colorScheme.error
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val statusDot = if (discordState.inVc) {
                        MaterialTheme.extendedColorScheme.success
                    } else {
                        MaterialTheme.extendedColorScheme.warning
                    }
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(statusDot)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (discordState.inVc) "Discord Voice Active" else "Discord VC ended",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (discordState.isRecording) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = MaterialTheme.colorScheme.errorContainer
                        ) {
                            Text(
                                text = "REC VC",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontWeight = FontWeight.Bold
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (discordState.isMicActive) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = MaterialTheme.shapes.extraSmall,
                            color = MaterialTheme.extendedColorScheme.successContainer
                        ) {
                            Text(
                                text = "MIC ON",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = MaterialTheme.extendedColorScheme.onSuccessContainer,
                                    fontWeight = FontWeight.Bold
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            discordState.channelTitle?.let { title ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    maxLines = 1
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Record VC Button
                Button(
                    onClick = { onToggleDiscordRecord { _, _ -> } },
                    colors = if (discordState.isRecording) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Default.FiberManualRecord,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (discordState.isRecording) "Stop Rec (${syncedChunksCount * 10}s)" else "Record VC",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                // Phone Mic Button
                Button(
                    onClick = { onToggleDiscordMic { _, _ -> } },
                    colors = if (discordState.isMicActive) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.extendedColorScheme.success,
                            contentColor = MaterialTheme.extendedColorScheme.onSuccess
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.extendedColorScheme.success
                        )
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Default.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (discordState.isMicActive) "Mute Mic" else "Phone Mic",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            if (discordState.isMicActive) {
                Spacer(modifier = Modifier.height(10.dp))
                AudioTuningSection(
                    micLevelProvider = micLevelProvider,
                    micGain = micGain,
                    onSetMicGain = onSetMicGain,
                    micSourceMode = micSourceMode,
                    onSetMicSourceMode = onSetMicSourceMode,
                    isNoiseSuppressionEnabled = isNoiseSuppressionEnabled,
                    onSetNoiseSuppression = onSetNoiseSuppression,
                    isEchoCancellationEnabled = isEchoCancellationEnabled,
                    onSetEchoCancellation = onSetEchoCancellation,
                    isNoiseGateEnabled = isNoiseGateEnabled,
                    onSetNoiseGate = onSetNoiseGate
                )
            }

            if (discordState.isRecording) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.error)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Streaming 10s audio segments to phone • $syncedChunksCount synced",
                        style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                    )
                }
            }

            if (lastSavedRecording != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.extendedColorScheme.successContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.AudioFile,
                            contentDescription = null,
                            tint = MaterialTheme.extendedColorScheme.onSuccessContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = lastSavedRecording,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.extendedColorScheme.onSuccessContainer,
                                fontWeight = FontWeight.Medium
                            )
                        )
                    }
                }
            }
        }
    }
}

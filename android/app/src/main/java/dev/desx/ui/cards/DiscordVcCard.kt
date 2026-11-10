package dev.desx.ui.cards

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.sp
import dev.desx.audio.MicSourceMode
import dev.desx.model.DiscordVcStateData
import dev.desx.ui.audio.AudioTuningSection
import dev.desx.ui.theme.*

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
    Card(
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (discordState.isRecording) DeckDanger else DeckBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (discordState.inVc) DeckSuccess else DeckWarning)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (discordState.inVc) "Discord Voice Active" else "Discord VC ended",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    if (discordState.isRecording) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = DeckDanger.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "REC VC",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = DeckDanger,
                                    fontWeight = FontWeight.Bold
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (discordState.isMicActive) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = DeckSuccess.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "MIC ON",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = DeckSuccess,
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
                        color = DeckTextSecondary,
                        fontSize = 12.sp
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
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (discordState.isRecording) DeckDanger else DeckSurfaceVariant,
                        contentColor = if (discordState.isRecording) M3OnError else DeckDanger
                    ),
                    shape = RoundedCornerShape(10.dp),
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
                        fontSize = 12.sp
                    )
                }

                // Phone Mic Button
                Button(
                    onClick = { onToggleDiscordMic { _, _ -> } },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (discordState.isMicActive) DeckSuccess else DeckSurfaceVariant,
                        contentColor = if (discordState.isMicActive) M3OnSuccess else DeckSuccess
                    ),
                    shape = RoundedCornerShape(10.dp),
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
                        fontSize = 12.sp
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
                            .background(DeckDanger)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Streaming 10s audio segments to phone • $syncedChunksCount synced",
                        style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary, fontSize = 11.sp)
                    )
                }
            }

            if (lastSavedRecording != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = DeckSuccess.copy(alpha = 0.15f),
                    border = BorderStroke(1.dp, DeckSuccess.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.AudioFile,
                            contentDescription = null,
                            tint = DeckSuccess,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = lastSavedRecording,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = DeckSuccess,
                                fontWeight = FontWeight.Medium,
                                fontSize = 11.sp
                            )
                        )
                    }
                }
            }
        }
    }
}

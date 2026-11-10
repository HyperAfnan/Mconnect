package dev.desx.ui.audio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.audio.MicSourceMode
import dev.desx.ui.theme.*

@Composable
fun AudioTuningSection(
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
    modifier: Modifier = Modifier
) {
    var showAudioTuning by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        MicLevelMeter(micLevelProvider = micLevelProvider)

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val gainPercent = (micGain * 100).toInt()
            val dbValue = 20 * Math.log10(micGain.toDouble().coerceAtLeast(0.01))
            val dbFormatted = String.format(java.util.Locale.US, "%.1f", dbValue)
            Text(
                text = "Volume Boost",
                style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary, fontSize = 11.sp)
            )
            Text(
                text = "$gainPercent% (${if (dbValue >= 0) "+" else ""}$dbFormatted dB)",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = DeckAccent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
        }
        Slider(
            value = micGain,
            onValueChange = onSetMicGain,
            valueRange = 0.5f..3.0f,
            steps = 24,
            colors = SliderDefaults.colors(
                thumbColor = DeckAccent,
                activeTrackColor = DeckAccent,
                inactiveTrackColor = DeckSurfaceVariant
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
        )

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable { showAudioTuning = !showAudioTuning }
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Tune,
                    contentDescription = null,
                    tint = DeckAccent,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Audio Tuning & DSP Settings",
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = DeckAccent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
            }
            Text(
                text = if (showAudioTuning) "▲ Hide" else "▼ Show",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = DeckTextSecondary,
                    fontSize = 11.sp
                )
            )
        }

        if (showAudioTuning) {
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = DeckSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "Mic Pickup Mode",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = DeckTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isFarField = micSourceMode == MicSourceMode.CAMCORDER
                        FilterChip(
                            selected = isFarField,
                            onClick = { onSetMicSourceMode(MicSourceMode.CAMCORDER) },
                            label = { Text("Desk (Far-Field)", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = DeckAccent.copy(alpha = 0.25f),
                                selectedLabelColor = DeckAccent
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !isFarField,
                            onClick = { onSetMicSourceMode(MicSourceMode.MIC) },
                            label = { Text("Handset (Close)", fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = DeckAccent.copy(alpha = 0.25f),
                                selectedLabelColor = DeckAccent
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = DeckDarkBg.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Noise Suppression",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                            Text(
                                text = "Hardware DSP filter for fans & hum",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextSecondary,
                                    fontSize = 10.sp
                                )
                            )
                        }
                        Switch(
                            checked = isNoiseSuppressionEnabled,
                            onCheckedChange = onSetNoiseSuppression,
                            modifier = Modifier.scale(0.8f)
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Echo Cancellation (AEC)",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                            Text(
                                text = "Removes desktop speaker reflections",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextSecondary,
                                    fontSize = 10.sp
                                )
                            )
                        }
                        Switch(
                            checked = isEchoCancellationEnabled,
                            onCheckedChange = onSetEchoCancellation,
                            modifier = Modifier.scale(0.8f)
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Spectral Noise Gate",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                            Text(
                                text = "Smoothly cuts silence below room floor",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = DeckTextSecondary,
                                    fontSize = 10.sp
                                )
                            )
                        }
                        Switch(
                            checked = isNoiseGateEnabled,
                            onCheckedChange = onSetNoiseGate,
                            modifier = Modifier.scale(0.8f)
                        )
                    }
                }
            }
        }
    }
}

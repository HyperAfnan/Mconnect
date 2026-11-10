package dev.desx.ui.cards

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.model.ObsStateData
import dev.desx.ui.theme.*

@Composable
fun ObsStudioCard(
    obsState: ObsStateData,
    onSetObsScene: (String, (Boolean, String) -> Unit) -> Unit,
    onToggleObsRecord: ((Boolean, String) -> Unit) -> Unit,
    onToggleObsVirtualCam: ((Boolean, String) -> Unit) -> Unit,
    onToggleObsWindow: ((Boolean, String) -> Unit) -> Unit,
    onToggleObsSource: (String, Long, Boolean, (Boolean, String) -> Unit) -> Unit,
    onShowSnackbar: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var pendingObsScene by remember { mutableStateOf<String?>(null) }
    if (obsState.currentScene == pendingObsScene) {
        pendingObsScene = null
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = DeckSurface),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (obsState.isRecording) DeckDanger else DeckBorder),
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
                            .background(if (obsState.isRecording) DeckDanger else DeckAccent)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "OBS Studio",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    if (obsState.isRecording) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = DeckDanger.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "REC",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = DeckDanger,
                                    fontWeight = FontWeight.Bold
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (obsState.isVirtualCam) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = DeckAccent.copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = "CAM",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = DeckAccent,
                                    fontWeight = FontWeight.Bold
                                ),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                IconButton(
                    onClick = { onToggleObsWindow { _, _ -> } },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "Focus OBS Window",
                        tint = DeckTextSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { onToggleObsRecord { _, _ -> } },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (obsState.isRecording) DeckDanger else DeckSurfaceVariant,
                        contentColor = if (obsState.isRecording) M3OnError else DeckDanger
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
                        text = if (obsState.isRecording) "Stop Rec" else "Record",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }

                Button(
                    onClick = { onToggleObsVirtualCam { _, _ -> } },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (obsState.isVirtualCam) DeckAccent else DeckSurfaceVariant,
                        contentColor = if (obsState.isVirtualCam) M3OnPrimary else DeckAccent
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        Icons.Default.Videocam,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (obsState.isVirtualCam) "Stop Cam" else "Virtual Cam",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }

            if (obsState.scenes.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Scenes",
                    style = MaterialTheme.typography.labelSmall.copy(color = DeckTextSecondary, fontWeight = FontWeight.SemiBold)
                )
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(obsState.scenes) { scene ->
                        val isSelected = scene == (pendingObsScene ?: obsState.currentScene)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) DeckAccent else DeckSurfaceVariant,
                            border = BorderStroke(1.dp, if (isSelected) DeckAccent else DeckBorder),
                            modifier = Modifier.clickable {
                                pendingObsScene = scene
                                onSetObsScene(scene) { success, msg ->
                                    if (!success) {
                                        pendingObsScene = null
                                        onShowSnackbar("OBS: $msg")
                                    }
                                }
                            }
                        ) {
                            Text(
                                text = scene,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = if (isSelected) M3OnPrimary else DeckTextPrimary,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                ),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            if (obsState.sources.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Sources",
                    style = MaterialTheme.typography.labelSmall.copy(color = DeckTextSecondary, fontWeight = FontWeight.SemiBold)
                )
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(obsState.sources, key = { it.id }) { source ->
                        val currentSceneName = obsState.currentScene ?: ""
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (source.enabled) DeckSurfaceVariant else DeckDarkBg,
                            border = BorderStroke(1.dp, if (source.enabled) DeckAccent.copy(alpha = 0.5f) else DeckBorder),
                            modifier = Modifier.clickable {
                                onToggleObsSource(currentSceneName, source.id, !source.enabled) { success, msg ->
                                    if (!success) {
                                        onShowSnackbar("Failed to toggle source: $msg")
                                    }
                                }
                            }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = if (source.enabled) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                                    contentDescription = if (source.enabled) "Hide Source" else "Show Source",
                                    tint = if (source.enabled) DeckAccent else DeckTextSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = source.name,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = if (source.enabled) DeckTextPrimary else DeckTextSecondary,
                                        fontWeight = if (source.enabled) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

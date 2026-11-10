package dev.desx.ui.macro

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.desx.model.DeckTile
import dev.desx.ui.theme.*

@Composable
fun MacroDeckTab(
    tiles: List<DeckTile>,
    isCameraStreaming: Boolean,
    cameraResolution: String,
    isDiscordMicActive: Boolean,
    onNavigateToTools: () -> Unit,
    onTriggerAction: (String, (Boolean, String) -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Ambient quick-status banners if active background hardware is engaged
        if (isCameraStreaming) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = DeckSuccess.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, DeckSuccess.copy(alpha = 0.4f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clickable { onNavigateToTools() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(DeckSuccess)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Virtual Camera LIVE ($cameraResolution)",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = FontWeight.Bold,
                                color = DeckSuccess
                            )
                        )
                    }
                    Text(
                        text = "Manage in Tools ▾",
                        style = MaterialTheme.typography.labelSmall.copy(color = DeckTextSecondary)
                    )
                }
            }
        }

        if (isDiscordMicActive) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = DeckAccent.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, DeckAccent.copy(alpha = 0.4f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clickable { onNavigateToTools() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Mic,
                            contentDescription = null,
                            tint = DeckAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Phone Microphone LIVE",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = FontWeight.Bold,
                                color = DeckAccent
                            )
                        )
                    }
                    Text(
                        text = "Manage in Tools ▾",
                        style = MaterialTheme.typography.labelSmall.copy(color = DeckTextSecondary)
                    )
                }
            }
        }

        DeckTileGrid(
            tiles = tiles,
            onTriggerAction = onTriggerAction,
            modifier = Modifier.fillMaxSize()
        )
    }
}

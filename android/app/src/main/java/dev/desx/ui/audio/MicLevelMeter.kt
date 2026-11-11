package dev.desx.ui.audio

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.desx.ui.theme.extendedColorScheme

@Composable
fun MicLevelMeter(
    micLevelProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    val level = micLevelProvider()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Mic Input Level",
                style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
            )
            Text(
                text = if (level > 0.05f) "Transmitting voice" else "Idle / Silence",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = if (level > 0.05f) MaterialTheme.extendedColorScheme.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold
                )
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { level },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = if (level > 0.7f) MaterialTheme.colorScheme.error else MaterialTheme.extendedColorScheme.success,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}

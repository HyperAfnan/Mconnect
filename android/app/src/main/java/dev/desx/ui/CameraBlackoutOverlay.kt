package dev.desx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.ui.theme.extendedColorScheme

@Composable
fun CameraBlackoutOverlay(
    isTorchEnabled: Boolean,
    onToggleTorch: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { onExit() }
                )
            }
            .systemBarsPadding()
            .padding(24.dp)
    ) {
        // Top action bar: Torch toggle & Exit button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onToggleTorch,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color(0xFF1E1E1E),
                    contentColor = if (isTorchEnabled) Color(0xFFFFD54F) else Color(0xFF888888)
                )
            ) {
                Icon(
                    imageVector = if (isTorchEnabled) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                    contentDescription = "Torch Fill Light"
                )
            }

            IconButton(
                onClick = onExit,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color(0xFF1E1E1E),
                    contentColor = Color(0xFFCCCCCC)
                )
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Exit Blackout Mode"
                )
            }
        }

        // Center HUD
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.extendedColorScheme.success)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "VIRTUAL CAMERA LIVE",
                    color = Color(0xFFCCCCCC),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "1080p @ 30fps • Low-Power OLED Studio Mode",
                color = Color(0xFF888888),
                style = MaterialTheme.typography.bodySmall
            )

            Spacer(modifier = Modifier.height(24.dp))

            Surface(
                color = Color(0xFF141414),
                shape = MaterialTheme.shapes.small
            ) {
                Text(
                    text = "Double-tap anywhere to wake deck",
                    color = Color(0xFF888888),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }
    }
}

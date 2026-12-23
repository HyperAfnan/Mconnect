package dev.desx.ui.cards

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeveloperMode
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.StopScreenShare
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.desx.adb.WirelessAdbManager
import dev.desx.model.AdbWirelessStateData
import dev.desx.model.ScreenShareStateData
import dev.desx.ui.theme.extendedColorScheme

@Composable
fun WirelessAdbCard(
    adbState: AdbWirelessStateData,
    screenShareState: ScreenShareStateData = ScreenShareStateData(),
    hasPermission: Boolean,
    isEnabledOnDevice: Boolean,
    isHostConnected: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onStartScreenShare: () -> Unit = {},
    onStopScreenShare: () -> Unit = {},
    onOpenDeveloperOptions: () -> Unit,
    onShowSnackbar: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val successColor = MaterialTheme.extendedColorScheme.success
    val warningColor = MaterialTheme.extendedColorScheme.warning

    val isBusy = adbState.state in listOf("enabling", "discovering", "connecting")
    val isConnected = adbState.connected
    val needsSetup = !hasPermission || adbState.state == "permission_required"
    val needsPairing = adbState.state == "pair_required"

    val statusText = when {
        isConnected -> "Connected"
        isBusy -> when (adbState.state) {
            "enabling" -> "Enabling..."
            "discovering" -> "Finding port..."
            else -> "Connecting..."
        }
        needsPairing -> "Pair Required"
        needsSetup -> "Needs Setup"
        adbState.state == "error" -> "Error"
        isEnabledOnDevice -> "Ready"
        else -> "Off"
    }

    val badgeColor = when {
        isConnected -> successColor
        isBusy || needsSetup || needsPairing -> warningColor
        adbState.state == "error" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    OutlinedCard(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (isConnected) successColor.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                        imageVector = Icons.Default.DeveloperMode,
                        contentDescription = null,
                        tint = if (isConnected) successColor else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Wireless Debugging",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        )
                        Text(
                            text = adbState.endpoint?.takeIf { isConnected }
                                ?: adbState.message
                                ?: "Auto-connect ADB over Wi-Fi for screen sharing",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = badgeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = badgeColor
                        ),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (needsSetup) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "One-time setup over USB so MConnect can toggle Wireless Debugging:",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                        Text(
                            text = WirelessAdbManager.GRANT_PERMISSION_COMMAND,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(
                                        ClipData.newPlainText(
                                            "MConnect ADB Grant",
                                            WirelessAdbManager.GRANT_PERMISSION_COMMAND
                                        )
                                    )
                                    onShowSnackbar("Grant command copied")
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Copy")
                            }
                            OutlinedButton(
                                onClick = onOpenDeveloperOptions,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Dev Options")
                            }
                        }
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isConnected) {
                    OutlinedButton(
                        onClick = onDisconnect,
                        enabled = isHostConnected,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Disconnect ADB")
                    }
                } else {
                    Button(
                        onClick = onConnect,
                        enabled = isHostConnected && !isBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(if (hasPermission) "Enable & Connect" else "Connect (if already on)")
                    }
                    if (!hasPermission && !needsSetup) {
                        OutlinedButton(onClick = onOpenDeveloperOptions) {
                            Text("Dev Options")
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            val isScreenBusy = screenShareState.state in listOf("connecting", "stopping")
            val isScreenActive = screenShareState.active
            val screenBadgeText = when {
                isScreenActive -> "Live"
                screenShareState.state == "connecting" -> "Starting..."
                screenShareState.state == "stopping" -> "Stopping..."
                screenShareState.state == "error" -> "Error"
                else -> "Off"
            }
            val screenBadgeColor = when {
                isScreenActive -> successColor
                isScreenBusy -> warningColor
                screenShareState.state == "error" -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Screen Share (scrcpy)",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    )
                    Text(
                        text = screenShareState.message
                            ?: "Mirror your phone screen wirelessly on the desktop",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = screenBadgeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = screenBadgeText,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = screenBadgeColor
                        ),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (isScreenActive) {
                OutlinedButton(
                    onClick = onStopScreenShare,
                    enabled = isHostConnected && !isScreenBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Default.StopScreenShare,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Stop Sharing")
                }
            } else {
                Button(
                    onClick = onStartScreenShare,
                    enabled = isHostConnected && !isScreenBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isScreenBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.ScreenShare,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Share Screen")
                }
            }
        }
    }
}

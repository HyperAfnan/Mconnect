package dev.desx.ui.cards

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.StopScreenShare
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeveloperMode
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.desx.adb.WirelessAdbManager
import dev.desx.model.AdbWirelessStateData
import dev.desx.model.ScreenShareStartParams
import dev.desx.model.ScreenShareStateData
import dev.desx.screen.ScreenSharePreset
import dev.desx.ui.theme.extendedColorScheme

@Composable
fun WirelessAdbCard(
    adbState: AdbWirelessStateData,
    screenShareState: ScreenShareStateData = ScreenShareStateData(),
    screenShareParams: ScreenShareStartParams = ScreenShareStartParams(),
    hasPermission: Boolean,
    isEnabledOnDevice: Boolean,
    isHostConnected: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onPairWithCode: (String) -> Unit = {},
    onStartScreenShare: () -> Unit = {},
    onStopScreenShare: () -> Unit = {},
    onSelectPreset: (ScreenSharePreset) -> Unit = {},
    onUpdateScreenFlags: (
        audio: Boolean,
        stayAwake: Boolean,
        turnScreenOff: Boolean,
        viewOnly: Boolean,
        newDisplay: Boolean
    ) -> Unit = { _, _, _, _, _ -> },
    onOpenDeveloperOptions: () -> Unit,
    onShowSnackbar: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val successColor = MaterialTheme.extendedColorScheme.success
    val warningColor = MaterialTheme.extendedColorScheme.warning

    var pairingCode by remember { mutableStateOf("") }
    var showPairInput by remember { mutableStateOf(false) }
    var showScreenOptions by remember { mutableStateOf(false) }

    val isBusy = adbState.state in listOf("enabling", "discovering", "connecting", "pairing")
    val isConnected = adbState.connected
    val needsSetup = !hasPermission || adbState.state == "permission_required"
    val needsPairing = adbState.state == "pair_required"

    val statusText = when {
        isConnected -> "Connected"
        isBusy -> when (adbState.state) {
            "enabling" -> "Enabling..."
            "discovering" -> "Finding port..."
            "pairing" -> "Pairing..."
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
            color = if (isConnected || screenShareState.active) successColor.copy(alpha = 0.6f)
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

            if (needsPairing || showPairInput) {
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
                            text = "Open Wireless Debugging → Pair device with pairing code, then enter the 6-digit code:",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = pairingCode,
                                onValueChange = { input ->
                                    pairingCode = input.filter { it.isDigit() }.take(6)
                                },
                                label = { Text("6-digit code") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    onPairWithCode(pairingCode)
                                    pairingCode = ""
                                },
                                enabled = isHostConnected && !isBusy && pairingCode.length == 6
                            ) {
                                Text("Pair")
                            }
                        }
                    }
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
                        Text(if (hasPermission) "Enable & Connect" else "Connect")
                    }
                    if (!needsPairing) {
                        OutlinedButton(onClick = { showPairInput = !showPairInput }) {
                            Text(if (showPairInput) "Hide" else "Pair Code")
                        }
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
                        imageVector = Icons.AutoMirrored.Filled.StopScreenShare,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Stop Sharing")
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = onStartScreenShare,
                        enabled = isHostConnected && !isScreenBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isScreenBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ScreenShare,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Share Screen")
                    }
                    TextButton(onClick = { showScreenOptions = !showScreenOptions }) {
                        Text("Options")
                        Icon(
                            imageVector = if (showScreenOptions) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            AnimatedVisibility(visible = showScreenOptions && !isScreenActive) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        ScreenSharePreset.entries.forEach { preset ->
                            FilterChip(
                                selected = screenShareParams.maxSize == preset.maxSize &&
                                    screenShareParams.videoBitRateMbps == preset.bitrateMbps,
                                onClick = { onSelectPreset(preset) },
                                label = { Text(preset.label) }
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        FilterChip(
                            selected = screenShareParams.audio,
                            onClick = {
                                onUpdateScreenFlags(
                                    !screenShareParams.audio,
                                    screenShareParams.stayAwake,
                                    screenShareParams.turnScreenOff,
                                    screenShareParams.viewOnly,
                                    screenShareParams.newDisplay
                                )
                            },
                            label = { Text("Audio") }
                        )
                        FilterChip(
                            selected = screenShareParams.turnScreenOff,
                            onClick = {
                                onUpdateScreenFlags(
                                    screenShareParams.audio,
                                    screenShareParams.stayAwake,
                                    !screenShareParams.turnScreenOff,
                                    screenShareParams.viewOnly,
                                    screenShareParams.newDisplay
                                )
                            },
                            label = { Text("Screen Off") }
                        )
                        FilterChip(
                            selected = screenShareParams.stayAwake,
                            onClick = {
                                onUpdateScreenFlags(
                                    screenShareParams.audio,
                                    !screenShareParams.stayAwake,
                                    screenShareParams.turnScreenOff,
                                    screenShareParams.viewOnly,
                                    screenShareParams.newDisplay
                                )
                            },
                            label = { Text("Stay Awake") }
                        )
                        FilterChip(
                            selected = screenShareParams.viewOnly,
                            onClick = {
                                onUpdateScreenFlags(
                                    screenShareParams.audio,
                                    screenShareParams.stayAwake,
                                    screenShareParams.turnScreenOff,
                                    !screenShareParams.viewOnly,
                                    screenShareParams.newDisplay
                                )
                            },
                            label = { Text("View Only") }
                        )
                        FilterChip(
                            selected = screenShareParams.newDisplay,
                            onClick = {
                                onUpdateScreenFlags(
                                    screenShareParams.audio,
                                    screenShareParams.stayAwake,
                                    screenShareParams.turnScreenOff,
                                    screenShareParams.viewOnly,
                                    !screenShareParams.newDisplay
                                )
                            },
                            label = { Text("Virtual Display") }
                        )
                    }
                }
            }
        }
    }
}

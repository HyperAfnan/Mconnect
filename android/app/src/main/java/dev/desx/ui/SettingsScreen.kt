package dev.desx.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.camera.core.CameraSelector
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.adb.WirelessAdbManager
import dev.desx.model.ScreenShareStartParams
import dev.desx.screen.ScreenSharePreset
import dev.desx.ui.components.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    appVersionLabel: String,
    isBatteryOptimizationExempt: Boolean,
    onDisableBatteryOptimization: () -> Unit,
    autoAudioRoutingEnabled: Boolean,
    onToggleAutoAudioRouting: (Boolean) -> Unit,
    mutePcSpeakers: Boolean,
    onToggleMutePcSpeakers: (Boolean) -> Unit,
    autoBridgeEnabled: Boolean,
    onToggleAutoBridge: (Boolean) -> Unit,
    micGain: Float,
    onSetMicGain: (Float) -> Unit,
    isNoiseSuppressionEnabled: Boolean,
    onSetNoiseSuppression: (Boolean) -> Unit,
    isEchoCancellationEnabled: Boolean,
    onSetEchoCancellation: (Boolean) -> Unit,
    isNoiseGateEnabled: Boolean,
    onSetNoiseGate: (Boolean) -> Unit,
    isCameraStreaming: Boolean,
    cameraLensFacing: Int,
    onSelectCameraLens: (Int) -> Unit,
    isCameraTorchEnabled: Boolean,
    onToggleCameraTorch: (Boolean) -> Unit,
    cameraZoomRatio: Float,
    onSetCameraZoom: (Float) -> Unit,
    onEnterBlackoutMode: () -> Unit,
    screenShareParams: ScreenShareStartParams,
    onSelectScreenPreset: (ScreenSharePreset) -> Unit,
    onUpdateScreenAudio: (Boolean) -> Unit,
    onUpdateScreenTurnOff: (Boolean) -> Unit,
    onUpdateScreenStayAwake: (Boolean) -> Unit,
    onPairWirelessAdb: (String) -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    tempDevModeEnabled: Boolean,
    hasWriteSecureSettings: Boolean,
    isPermissionMonitoringDisabled: Boolean?,
    onToggleTempDevMode: (Boolean) -> Unit,
    isClipboardSyncEnabled: Boolean,
    onSetClipboardSyncEnabled: (Boolean) -> Unit,
    skipSensitiveClipboard: Boolean,
    onSetSkipSensitiveClipboard: (Boolean) -> Unit,
    syncClipboardImages: Boolean,
    onSetSyncClipboardImages: (Boolean) -> Unit,
    onPushClipboard: () -> Unit,
    onPullClipboard: () -> Unit,
    isNotificationSyncEnabled: Boolean,
    onSetNotificationSyncEnabled: (Boolean) -> Unit,
    ignoreOngoingNotifications: Boolean,
    onSetIgnoreOngoingNotifications: (Boolean) -> Unit,
    privacyModeNotifications: Boolean,
    onSetPrivacyModeNotifications: (Boolean) -> Unit,
    appNotificationsSummary: String,
    onOpenAppNotifications: () -> Unit,
    onOpenMenu: () -> Unit,
    onOpenUpdates: () -> Unit,
    onOpenAbout: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    fun showToast(message: String) {
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    // Placeholder state for Theme section (local UI state only; active app theme stays Lavender)
    var placeholderTheme by remember { mutableStateOf("Lavender") }
    var placeholderWallpaper by remember { mutableStateOf(false) }

    var adbPairingCode by remember { mutableStateOf("") }

    val selectedPreset = remember(screenShareParams.maxSize) {
        ScreenSharePreset.entries.firstOrNull { it.maxSize == screenShareParams.maxSize }
            ?: ScreenSharePreset.BALANCED
    }
    val presetSubtitle = "${if (selectedPreset.maxSize == 0) "Full size" else "${selectedPreset.maxSize}p"} · ${selectedPreset.maxFps} fps · ${selectedPreset.bitrateMbps} Mbps"
    val gainPercent = (micGain * 100f).roundToInt().coerceIn(50, 300)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    shape = RoundedCornerShape(12.dp),
                    containerColor = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface
                ) {
                    Text(data.visuals.message, fontSize = 14.sp)
                }
            }
        },
        topBar = {
            MConnectTopBar(
                title = "Settings",
                onOpenMenu = onOpenMenu,
                trailingAction = TopBarTrailingAction.None
            )
        }
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Theme (placeholder — local visual state only)
            item(key = "sec_theme") {
                Column {
                    SettingsSectionHeader("Theme")
                    SettingsCard {
                        SettingsChoiceRow(
                            label = "Color preset",
                            subtitle = if (placeholderWallpaper) {
                                "Wallpaper colors are on. Pick a preset to turn them off."
                            } else {
                                "Applies across the app"
                            },
                            options = listOf(
                                ChoiceOption("Lavender", "Lavender", Color(0xFFD0BCFF)),
                                ChoiceOption("Ocean", "Ocean", Color(0xFF8AD0EC)),
                                ChoiceOption("Forest", "Forest", Color(0xFF9CD49F))
                            ),
                            selectedId = if (placeholderWallpaper) null else placeholderTheme,
                            onSelect = {
                                placeholderTheme = it
                                placeholderWallpaper = false
                            }
                        )
                        SettingsToggleRow(
                            label = "Use wallpaper colors",
                            subtitle = "Material You, Android 12 and later",
                            checked = placeholderWallpaper,
                            onCheckedChange = { placeholderWallpaper = it },
                            showDivider = false
                        )
                    }
                }
            }

            // 2. Connection
            item(key = "sec_connection") {
                Column {
                    SettingsSectionHeader("Connection")
                    SettingsCard {
                        SettingsToggleRow(
                            label = "Background auto-connect",
                            subtitle = "Turns off battery optimization so the link stays up",
                            checked = isBatteryOptimizationExempt,
                            onCheckedChange = { onDisableBatteryOptimization() },
                            showDivider = false
                        )
                    }
                }
            }

            // 3. Audio
            item(key = "sec_audio") {
                Column {
                    SettingsSectionHeader("Audio")
                    SettingsCard {
                        SettingsToggleRow(
                            label = "Auto audio routing",
                            subtitle = "PC switches to Bluetooth, USB, then wired",
                            checked = autoAudioRoutingEnabled,
                            onCheckedChange = onToggleAutoAudioRouting
                        )
                        SettingsToggleRow(
                            label = "Mute PC speakers",
                            subtitle = "While PC audio plays on this phone",
                            checked = mutePcSpeakers,
                            onCheckedChange = onToggleMutePcSpeakers
                        )
                        SettingsToggleRow(
                            label = "Auto-bridge with headset",
                            subtitle = "Send PC audio here when a headset connects to this phone",
                            checked = autoBridgeEnabled,
                            onCheckedChange = onToggleAutoBridge,
                            showDivider = false
                        )
                    }
                }
            }

            // 4. Microphone
            item(key = "sec_mic") {
                Column {
                    SettingsSectionHeader("Microphone")
                    SettingsCard {
                        SettingsSliderRow(
                            label = "Volume boost",
                            valueText = "$gainPercent%",
                            value = gainPercent.toFloat(),
                            valueRange = 50f..300f,
                            steps = 0,
                            onValueChange = { raw ->
                                val stepped = ((raw / 10f).roundToInt() * 10).coerceIn(50, 300)
                                onSetMicGain(stepped / 100f)
                            }
                        )
                        SettingsToggleRow(
                            label = "Noise suppression",
                            subtitle = "Filters fans and hum",
                            checked = isNoiseSuppressionEnabled,
                            onCheckedChange = onSetNoiseSuppression
                        )
                        SettingsToggleRow(
                            label = "Echo cancellation",
                            subtitle = "Removes desktop speaker reflections",
                            checked = isEchoCancellationEnabled,
                            onCheckedChange = onSetEchoCancellation
                        )
                        SettingsToggleRow(
                            label = "Noise gate",
                            subtitle = "Cuts silence below the room floor",
                            checked = isNoiseGateEnabled,
                            onCheckedChange = onSetNoiseGate,
                            showDivider = false
                        )
                    }
                }
            }

            // 5. Camera
            item(key = "sec_camera") {
                Column {
                    SettingsSectionHeader("Camera")
                    SettingsCard {
                        SettingsChoiceRow(
                            label = "Lens",
                            subtitle = "Which phone camera to stream",
                            options = listOf(
                                ChoiceOption("back", "Back"),
                                ChoiceOption("front", "Front")
                            ),
                            selectedId = if (cameraLensFacing == CameraSelector.LENS_FACING_FRONT) "front" else "back",
                            onSelect = { id ->
                                val facing = if (id == "front") CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                                onSelectCameraLens(facing)
                            }
                        )
                        SettingsToggleRow(
                            label = "Torch fill light",
                            subtitle = "Light your face while streaming",
                            checked = isCameraTorchEnabled,
                            onCheckedChange = onToggleCameraTorch
                        )
                        SettingsSliderRow(
                            label = "Zoom",
                            valueText = String.format(java.util.Locale.US, "%.1fx", cameraZoomRatio),
                            value = cameraZoomRatio,
                            valueRange = 1f..4f,
                            steps = 0,
                            onValueChange = { raw ->
                                val rounded = (raw * 10f).roundToInt() / 10f
                                onSetCameraZoom(rounded.coerceIn(1f, 4f))
                            }
                        )
                        SettingsActionRow(
                            label = "OLED blackout mode",
                            subtitle = "Black out the screen while streaming",
                            buttonLabel = "Enter",
                            onClick = {
                                if (isCameraStreaming) {
                                    onEnterBlackoutMode()
                                } else {
                                    showToast("Start the camera first to use blackout mode")
                                }
                            },
                            showDivider = false
                        )
                    }
                }
            }

            // 6. Screen share
            item(key = "sec_screen_share") {
                Column {
                    SettingsSectionHeader("Screen share")
                    SettingsCard {
                        SettingsChoiceRow(
                            label = "Quality",
                            subtitle = presetSubtitle,
                            options = ScreenSharePreset.entries.map { ChoiceOption(it.name, it.label) },
                            selectedId = selectedPreset.name,
                            onSelect = { name ->
                                onSelectScreenPreset(ScreenSharePreset.fromName(name))
                            }
                        )
                        SettingsToggleRow(
                            label = "Audio",
                            subtitle = "Send phone audio with the screen",
                            checked = screenShareParams.audio,
                            onCheckedChange = onUpdateScreenAudio
                        )
                        SettingsToggleRow(
                            label = "Turn screen off",
                            subtitle = "Phone screen stays dark while sharing",
                            checked = screenShareParams.turnScreenOff,
                            onCheckedChange = onUpdateScreenTurnOff
                        )
                        SettingsToggleRow(
                            label = "Stay awake",
                            subtitle = "Phone does not sleep while sharing",
                            checked = screenShareParams.stayAwake,
                            onCheckedChange = onUpdateScreenStayAwake,
                            showDivider = false
                        )
                    }
                }
            }

            // 7. Wireless debugging
            item(key = "sec_adb") {
                Column {
                    SettingsSectionHeader("Wireless debugging")
                    SettingsCard {
                        SettingsCodeRow(
                            label = "Pair with code",
                            subtitle = "Wireless Debugging → Pair device with pairing code",
                            code = adbPairingCode,
                            onCodeChange = { adbPairingCode = it },
                            onSubmit = {
                                if (adbPairingCode.length == 6) {
                                    onPairWirelessAdb(adbPairingCode)
                                    adbPairingCode = ""
                                }
                            }
                        )
                        SettingsActionRow(
                            label = "One-time USB setup",
                            subtitle = "Copy the adb command that grants permission",
                            buttonLabel = "Copy",
                            onClick = {
                                val mgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                if (mgr != null) {
                                    runCatching {
                                        mgr.setPrimaryClip(
                                            ClipData.newPlainText(
                                                "ADB grant command",
                                                WirelessAdbManager.GRANT_PERMISSION_COMMAND
                                            )
                                        )
                                        showToast("Grant command copied")
                                    }
                                }
                            }
                        )
                        SettingsToggleRow(
                            label = "Temporary developer mode",
                            subtitle = when {
                                !hasWriteSecureSettings -> "Requires one-time USB setup below"
                                isPermissionMonitoringDisabled == false ->
                                    "On while connected (30s grace). Turn off permission monitoring in Developer options."
                                isPermissionMonitoringDisabled == true ->
                                    "On while connected, off 30s after disconnect · permission monitoring off"
                                Build.MANUFACTURER.lowercase() in setOf("realme", "oppo", "oneplus") ->
                                    "On while connected (30s grace). Disable permission monitoring once manually."
                                else -> "On while connected, off 30s after disconnect"
                            },
                            checked = tempDevModeEnabled && hasWriteSecureSettings,
                            onCheckedChange = onToggleTempDevMode
                        )
                        SettingsActionRow(
                            label = "Developer options",
                            subtitle = "Open Android developer settings",
                            buttonLabel = "Open",
                            onClick = onOpenDeveloperOptions,
                            showDivider = false
                        )
                    }
                }
            }

            // 8. Clipboard
            item(key = "sec_clipboard") {
                Column {
                    SettingsSectionHeader("Clipboard")
                    SettingsCard {
                        SettingsToggleRow(
                            label = "Clipboard sync",
                            subtitle = "Keep both clipboards matched",
                            checked = isClipboardSyncEnabled,
                            onCheckedChange = onSetClipboardSyncEnabled
                        )
                        SettingsToggleRow(
                            label = "Skip sensitive content",
                            subtitle = "Never sync passwords and similar",
                            checked = skipSensitiveClipboard,
                            onCheckedChange = onSetSkipSensitiveClipboard
                        )
                        SettingsToggleRow(
                            label = "Sync images",
                            subtitle = "Lossless up to 10 MB, compressed above",
                            checked = syncClipboardImages,
                            onCheckedChange = onSetSyncClipboardImages
                        )
                        SettingsActionRow(
                            label = "Push to desktop",
                            subtitle = "Send this phone clipboard now",
                            buttonLabel = "Push",
                            onClick = {
                                onPushClipboard()
                                showToast("Clipboard sent to PC")
                            }
                        )
                        SettingsActionRow(
                            label = "Pull from desktop",
                            subtitle = "Fetch the PC clipboard now",
                            buttonLabel = "Pull",
                            onClick = {
                                onPullClipboard()
                                showToast("Clipboard requested from PC")
                            },
                            showDivider = false
                        )
                    }
                }
            }

            // 9. Notifications
            item(key = "sec_notifications") {
                Column {
                    SettingsSectionHeader("Notifications")
                    SettingsCard {
                        SettingsToggleRow(
                            label = "Notification sync",
                            subtitle = "Forward phone alerts to your PC",
                            checked = isNotificationSyncEnabled,
                            onCheckedChange = onSetNotificationSyncEnabled
                        )
                        SettingsToggleRow(
                            label = "Ignore ongoing alerts",
                            subtitle = "Skips media controls and download progress",
                            checked = ignoreOngoingNotifications,
                            onCheckedChange = onSetIgnoreOngoingNotifications
                        )
                        SettingsToggleRow(
                            label = "Privacy mode",
                            subtitle = "Hides message text on the desktop",
                            checked = privacyModeNotifications,
                            onCheckedChange = onSetPrivacyModeNotifications
                        )
                        SettingsActionRow(
                            label = "Notification access",
                            subtitle = "Android permission needed to read alerts",
                            buttonLabel = "Open",
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                }
                            }
                        )
                        SettingsNavRow(
                            label = "App notifications",
                            subtitle = appNotificationsSummary,
                            onClick = onOpenAppNotifications,
                            showDivider = false
                        )
                    }
                }
            }

            // 10. About
            item(key = "sec_about") {
                Column {
                    SettingsSectionHeader("About")
                    SettingsCard {
                        SettingsNavRow(
                            label = "Updates",
                            subtitle = "Check, install and read changelogs",
                            onClick = onOpenUpdates
                        )
                        SettingsNavRow(
                            label = "About Mconnect",
                            subtitle = "Version $appVersionLabel and creator",
                            onClick = onOpenAbout,
                            showDivider = false
                        )
                    }
                }
            }
        }
    }
}

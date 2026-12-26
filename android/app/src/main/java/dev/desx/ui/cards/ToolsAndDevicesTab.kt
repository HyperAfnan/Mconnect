package dev.desx.ui.cards

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.desx.audio.MicSourceMode
import dev.desx.connection.ConnectionStatus
import dev.desx.model.*
import dev.desx.screen.ScreenSharePreset

@Composable
fun ToolsAndDevicesTab(
    audioRoutingState: AudioRoutingStateData,
    onToggleAutoAudioRoute: () -> Unit,
    onRouteAudioNow: () -> Unit,
    audioBridgeState: AudioBridgeStateData = AudioBridgeStateData(),
    isProjectionActive: Boolean = false,
    onSelectBridgeDirection: (String) -> Unit = {},
    onToggleAutoBridge: (Boolean) -> Unit = {},
    onToggleMutePcSpeakers: (Boolean) -> Unit = {},
    onRequestProjectionPermission: () -> Unit = {},
    isNotificationSyncEnabled: Boolean,
    isNotificationPermissionGranted: Boolean,
    blockedCount: Int,
    onToggleNotificationSync: (Boolean) -> Unit,
    onOpenNotificationFilterSheet: () -> Unit,
    isClipboardSyncEnabled: Boolean,
    lastSyncedClipboardText: String?,
    lastSyncedClipboardTimestamp: Long,
    lastSyncedClipboardDirection: String,
    connectionStatus: ConnectionStatus,
    onToggleClipboardSync: () -> Unit,
    onPushClipboard: () -> Unit,
    onPullClipboard: () -> Unit,
    cameraState: CameraStateData,
    isStreaming: Boolean,
    isTorchEnabled: Boolean,
    lensFacing: Int,
    zoomRatio: Float,
    cameraError: String?,
    onToggleCamera: () -> Unit,
    onToggleTorch: () -> Unit,
    onSwitchLens: () -> Unit,
    onSetZoom: (Float) -> Unit,
    onEnterBlackoutMode: () -> Unit,
    onClearCameraError: () -> Unit,
    discordState: DiscordVcStateData?,
    syncedChunksCount: Int,
    lastSavedRecording: String?,
    micLevel: Float,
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
    obsState: ObsStateData?,
    onSetObsScene: (String, (Boolean, String) -> Unit) -> Unit,
    onToggleObsRecord: ((Boolean, String) -> Unit) -> Unit,
    onToggleObsVirtualCam: ((Boolean, String) -> Unit) -> Unit,
    onToggleObsWindow: ((Boolean, String) -> Unit) -> Unit,
    onToggleObsSource: (String, Long, Boolean, (Boolean, String) -> Unit) -> Unit,
    isBatteryOptimizationExempt: Boolean = true,
    onDisableBatteryOptimization: () -> Unit = {},
    adbWirelessState: AdbWirelessStateData = AdbWirelessStateData(),
    screenShareState: ScreenShareStateData = ScreenShareStateData(),
    screenShareParams: ScreenShareStartParams = ScreenShareStartParams(),
    hasAdbPermission: Boolean = false,
    isAdbEnabledOnDevice: Boolean = false,
    onConnectWirelessAdb: () -> Unit = {},
    onDisconnectWirelessAdb: () -> Unit = {},
    onPairWirelessAdb: (String) -> Unit = {},
    onStartScreenShare: () -> Unit = {},
    onStopScreenShare: () -> Unit = {},
    onSelectScreenPreset: (ScreenSharePreset) -> Unit = {},
    onUpdateScreenFlags: (Boolean, Boolean, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _, _ -> },
    onOpenDeveloperOptions: () -> Unit = {},
    onShowSnackbar: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (!isBatteryOptimizationExempt) {
            item {
                BatteryOptimizationCard(
                    onDisableBatteryOptimization = onDisableBatteryOptimization
                )
            }
        }

        item {
            AudioBridgeCard(
                bridgeState = audioBridgeState,
                isProjectionActive = isProjectionActive,
                isHostConnected = connectionStatus == ConnectionStatus.CONNECTED,
                onSelectDirection = onSelectBridgeDirection,
                onToggleAutoBridge = onToggleAutoBridge,
                onToggleMutePcSpeakers = onToggleMutePcSpeakers,
                onRequestProjectionPermission = onRequestProjectionPermission
            )
        }

        item {
            BluetoothAudioCard(
                audioRoutingState = audioRoutingState,
                onToggleAutoRoute = onToggleAutoAudioRoute,
                onRouteNow = onRouteAudioNow
            )
        }

        item {
            WirelessAdbCard(
                adbState = adbWirelessState,
                screenShareState = screenShareState,
                screenShareParams = screenShareParams,
                hasPermission = hasAdbPermission,
                isEnabledOnDevice = isAdbEnabledOnDevice,
                isHostConnected = connectionStatus == ConnectionStatus.CONNECTED,
                onConnect = onConnectWirelessAdb,
                onDisconnect = onDisconnectWirelessAdb,
                onPairWithCode = onPairWirelessAdb,
                onStartScreenShare = onStartScreenShare,
                onStopScreenShare = onStopScreenShare,
                onSelectPreset = onSelectScreenPreset,
                onUpdateScreenFlags = onUpdateScreenFlags,
                onOpenDeveloperOptions = onOpenDeveloperOptions,
                onShowSnackbar = onShowSnackbar
            )
        }

        item {
            NotificationSyncCard(
                isMasterEnabled = isNotificationSyncEnabled,
                isPermissionGranted = isNotificationPermissionGranted,
                blockedCount = blockedCount,
                onToggleMaster = onToggleNotificationSync,
                onOpenFilterSheet = onOpenNotificationFilterSheet
            )
        }

        item {
            ClipboardControlCard(
                isSyncEnabled = isClipboardSyncEnabled,
                lastSyncedText = lastSyncedClipboardText,
                lastSyncTimestamp = lastSyncedClipboardTimestamp,
                lastSyncDirection = lastSyncedClipboardDirection,
                isConnected = connectionStatus == ConnectionStatus.CONNECTED,
                onToggleSync = onToggleClipboardSync,
                onPushClipboard = onPushClipboard,
                onPullClipboard = onPullClipboard
            )
        }

        item {
            CameraControlCard(
                cameraState = cameraState,
                isStreaming = isStreaming,
                isTorchEnabled = isTorchEnabled,
                lensFacing = lensFacing,
                zoomRatio = zoomRatio,
                cameraError = cameraError,
                onToggleCamera = onToggleCamera,
                onToggleTorch = onToggleTorch,
                onSwitchLens = onSwitchLens,
                onSetZoom = onSetZoom,
                onEnterBlackoutMode = onEnterBlackoutMode,
                onClearError = onClearCameraError
            )
        }

        if (discordState != null &&
            (discordState.inVc || discordState.isRecording || discordState.isMicActive)
        ) {
            item {
                DiscordVcCard(
                    discordState = discordState,
                    syncedChunksCount = syncedChunksCount,
                    lastSavedRecording = lastSavedRecording,
                    micLevelProvider = { micLevel },
                    micGain = micGain,
                    onSetMicGain = onSetMicGain,
                    micSourceMode = micSourceMode,
                    onSetMicSourceMode = onSetMicSourceMode,
                    isNoiseSuppressionEnabled = isNoiseSuppressionEnabled,
                    onSetNoiseSuppression = onSetNoiseSuppression,
                    isEchoCancellationEnabled = isEchoCancellationEnabled,
                    onSetEchoCancellation = onSetEchoCancellation,
                    isNoiseGateEnabled = isNoiseGateEnabled,
                    onSetNoiseGate = onSetNoiseGate,
                    onToggleDiscordRecord = onToggleDiscordRecord,
                    onToggleDiscordMic = onToggleDiscordMic
                )
            }
        }

        if (obsState?.isRunning == true) {
            item {
                ObsStudioCard(
                    obsState = obsState,
                    onSetObsScene = onSetObsScene,
                    onToggleObsRecord = onToggleObsRecord,
                    onToggleObsVirtualCam = onToggleObsVirtualCam,
                    onToggleObsWindow = onToggleObsWindow,
                    onToggleObsSource = onToggleObsSource,
                    onShowSnackbar = onShowSnackbar
                )
            }
        }

        item {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

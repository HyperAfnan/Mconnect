package dev.desx.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

const val CURRENT_PROTOCOL_VERSION: Int = 2

@Serializable
data class WireMessage(
    val type: String,
    val id: String? = null,
    val payload: JsonElement? = null
)

@Serializable
data class HelloPayload(
    @SerialName("protocol_version")
    val protocolVersion: Int,
    @SerialName("device_id")
    val deviceId: String,
    @SerialName("client_name")
    val clientName: String
)

@Serializable
data class WelcomePayload(
    @SerialName("protocol_version")
    val protocolVersion: Int,
    @SerialName("daemon_id")
    val daemonId: String,
    val hostname: String,
    val capabilities: List<String> = emptyList()
)

@Serializable
data class AuthErrorPayload(
    val code: String,
    val message: String
)

@Serializable
data class PairRequestPayload(
    @SerialName("pairing_token")
    val pairingToken: String,
    @SerialName("device_id")
    val deviceId: String,
    @SerialName("device_name")
    val deviceName: String
)

@Serializable
data class PairResponsePayload(
    val status: String,
    @SerialName("cert_fingerprint_sha256")
    val certFingerprintSha256: String
)

@Serializable
data class CommandPayload(
    val action: String,
    val params: JsonObject? = null
)

@Serializable
data class CommandResultPayload(
    val success: Boolean,
    val action: String,
    val message: String,
    val data: JsonElement? = null
)

@Serializable
data class ProcessTask(
    val pid: Long = 0,
    val name: String = "",
    @SerialName("rss_mb")
    val rssMb: Long = 0,
    val percent: Float = 0f
)

@Serializable
data class SystemMetricsData(
    @SerialName("ram_total_mb")
    val ramTotalMb: Long = 0,
    @SerialName("ram_used_mb")
    val ramUsedMb: Long = 0,
    @SerialName("ram_percent")
    val ramPercent: Float = 0f,
    @SerialName("high_memory_warning")
    val highMemoryWarning: Boolean = false,
    val tasks: List<ProcessTask> = emptyList()
)

@Serializable
data class EventPayload(
    @SerialName("event_type")
    val eventType: String,
    val data: JsonElement? = null
)

@Serializable
data class ObsSourceItemData(
    val id: Long = 0,
    val name: String = "",
    val enabled: Boolean = true
)

@Serializable
data class ObsStateData(
    @SerialName("is_running")
    val isRunning: Boolean = false,
    @SerialName("current_scene")
    val currentScene: String? = null,
    val scenes: List<String> = emptyList(),
    val sources: List<ObsSourceItemData> = emptyList(),
    @SerialName("is_recording")
    val isRecording: Boolean = false,
    @SerialName("is_virtual_cam")
    val isVirtualCam: Boolean = false
)

@Serializable
data class DiscordVcStateData(
    @SerialName("in_vc")
    val inVc: Boolean = false,
    @SerialName("channel_title")
    val channelTitle: String? = null,
    @SerialName("is_recording")
    val isRecording: Boolean = false,
    @SerialName("is_mic_active")
    val isMicActive: Boolean = false
)

@Serializable
data class DiscordRecordingChunkData(
    @SerialName("session_id")
    val sessionId: String = "",
    @SerialName("chunk_index")
    val chunkIndex: Int = 0,
    @SerialName("is_last")
    val isLast: Boolean = false,
    @SerialName("data_b64")
    val dataB64: String = "",
    @SerialName("sha256")
    val sha256: String? = null
)

const val DEFAULT_ROUTING_CHECK_INTERVAL_SECS: Long = 5L

@Serializable
data class AudioRoutingStateData(
    @SerialName("enabled")
    val enabled: Boolean = true,
    @SerialName("is_connected")
    val isConnected: Boolean = false,
    @SerialName("device_name")
    val deviceName: String? = null,
    @SerialName("sink_name")
    val sinkName: String? = null,
    @SerialName("device_type")
    val deviceType: String? = null,
    @SerialName("is_active_output")
    val isActiveOutput: Boolean = false,
    @SerialName("check_interval_secs")
    val checkIntervalSecs: Long = DEFAULT_ROUTING_CHECK_INTERVAL_SECS
)

@Serializable
data class HeadsetInfoData(
    val connected: Boolean = false,
    @SerialName("device_type")
    val deviceType: String = "none",
    @SerialName("device_name")
    val deviceName: String? = null
)

@Serializable
data class AudioBridgeStateData(
    @SerialName("auto_enabled")
    val autoEnabled: Boolean = true,
    @SerialName("active_direction")
    val activeDirection: String = "off",
    @SerialName("manual_override")
    val manualOverride: String? = null,
    @SerialName("mute_pc_speakers")
    val mutePcSpeakers: Boolean = true,
    @SerialName("bitrate_kbps")
    val bitrateKbps: Int = 96,
    @SerialName("pc_headset")
    val pcHeadset: HeadsetInfoData = HeadsetInfoData(),
    @SerialName("phone_headset")
    val phoneHeadset: HeadsetInfoData = HeadsetInfoData(),
    @SerialName("projection_ready")
    val projectionReady: Boolean = false,
    val status: String = "idle",
    val error: String? = null
)

const val DEFAULT_UDP_DISCOVERY_PORT: Int = 8765

@Serializable
data class DiscoveryProbePayload(
    val type: String = "discover",
    @SerialName("protocol_version")
    val protocolVersion: String = "1"
)

@Serializable
data class DiscoveryAnnouncePayload(
    val type: String = "announce",
    @SerialName("protocol_version")
    val protocolVersion: String = "1",
    @SerialName("daemon_id")
    val daemonId: String,
    @SerialName("device_name")
    val deviceName: String,
    val port: Int = DEFAULT_UDP_DISCOVERY_PORT
)

@Serializable
data class CameraStateData(
    @SerialName("is_active")
    val isActive: Boolean = false,
    @SerialName("v4l2_device")
    val v4l2Device: String = "/dev/video10",
    @SerialName("device_label")
    val deviceLabel: String = "Virtual Camera",
    val resolution: String = "1920x1080",
    val fps: Int = 30,
    @SerialName("stream_port")
    val streamPort: Int = 8766,
    @SerialName("session_token")
    val sessionToken: String? = null,
    val lens: String = "back",
    @SerialName("torch_on")
    val torchOn: Boolean = false,
    @SerialName("zoom_ratio")
    val zoomRatio: Float = 1.0f
)

@Serializable
data class CameraStartResult(
    val status: String = "ready",
    @SerialName("stream_port")
    val streamPort: Int = 8766,
    @SerialName("session_token")
    val sessionToken: String = "",
    @SerialName("v4l2_device")
    val v4l2Device: String = "/dev/video10"
)

@Serializable
data class NotificationPostPayload(
    val key: String,
    @SerialName("package_name")
    val packageName: String,
    @SerialName("app_name")
    val appName: String,
    val title: String,
    val body: String,
    val subtext: String? = null,
    @SerialName("is_ongoing")
    val isOngoing: Boolean = false,
    @SerialName("is_clearable")
    val isClearable: Boolean = true,
    val category: String? = null,
    val timestamp: Long = 0L
)

@Serializable
data class NotificationRemovePayload(
    val key: String
)

@Serializable
data class NotificationDismissEventData(
    val key: String
)

@Serializable
data class NotificationBlockPackageEventData(
    @SerialName("package_name")
    val packageName: String
)

@Serializable
data class ClipboardSetPayload(
    val text: String,
    val timestamp: Long = 0L
)

@Serializable
data class ClipboardUpdateEventData(
    val text: String,
    val timestamp: Long = 0L,
    val source: String = "desktop"
)

@Serializable
data class ClipboardGetResult(
    val kind: String? = null,
    val text: String = "",
    val mime: String? = null,
    @SerialName("size_bytes")
    val sizeBytes: Long = 0L,
    val sha256: String? = null,
    @SerialName("chunk_size")
    val chunkSize: Int = 32_768,
    @SerialName("total_chunks")
    val totalChunks: Int = 0,
    @SerialName("transfer_id")
    val transferId: String? = null,
    val timestamp: Long = 0L
)

@Serializable
data class ClipboardImageOfferData(
    @SerialName("transfer_id")
    val transferId: String,
    val mime: String,
    @SerialName("size_bytes")
    val sizeBytes: Long,
    val sha256: String,
    @SerialName("chunk_size")
    val chunkSize: Int = 32_768,
    @SerialName("total_chunks")
    val totalChunks: Int,
    val timestamp: Long = 0L,
    val source: String = "desktop"
)

@Serializable
data class ClipboardImageAbortData(
    @SerialName("transfer_id")
    val transferId: String,
    val reason: String = ""
)

@Serializable
data class ClipboardImageAckData(
    @SerialName("transfer_id")
    val transferId: String,
    val success: Boolean = false,
    val reason: String? = null
)

@Serializable
data class AdbWirelessStateData(
    val enabled: Boolean = false,
    val connected: Boolean = false,
    val endpoint: String? = null,
    val state: String = "disconnected",
    val message: String? = null
)

@Serializable
data class AdbWirelessSetEnabledEventData(
    val enabled: Boolean = false
)

@Serializable
data class RemoteToggleEventData(
    val enabled: Boolean = false
)

@Serializable
data class AdbWirelessReportPayload(
    val enabled: Boolean,
    @SerialName("permission_granted")
    val permissionGranted: Boolean,
    val error: String? = null
)

@Serializable
data class AdbWirelessPairPayload(
    @SerialName("pairing_code")
    val pairingCode: String
)

@Serializable
data class ScreenShareStartParams(
    @SerialName("max_size")
    val maxSize: Int = 1280,
    @SerialName("max_fps")
    val maxFps: Int = 60,
    @SerialName("video_bit_rate_mbps")
    val videoBitRateMbps: Int = 8,
    val audio: Boolean = true,
    @SerialName("stay_awake")
    val stayAwake: Boolean = true,
    @SerialName("turn_screen_off")
    val turnScreenOff: Boolean = false,
    @SerialName("view_only")
    val viewOnly: Boolean = false,
    @SerialName("new_display")
    val newDisplay: Boolean = false,
    @SerialName("new_display_spec")
    val newDisplaySpec: String? = null
)

@Serializable
data class ScreenShareStateData(
    val active: Boolean = false,
    val serial: String? = null,
    val endpoint: String? = null,
    val pid: Long? = null,
    val state: String = "idle",
    val message: String? = null
)





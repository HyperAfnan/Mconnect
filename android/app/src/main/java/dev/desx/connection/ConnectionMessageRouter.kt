package dev.desx.connection

import android.content.Context
import android.util.Log
import dev.desx.model.*
import dev.desx.notifications.DeckNotificationListenerService
import dev.desx.notifications.NotificationFilterManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.WebSocket

/**
 * Decodes incoming WebSocket wire frames and dispatches them to typed handlers
 * on [DeckConnectionManager].
 */
internal class ConnectionMessageRouter(
    private val context: Context,
    private val json: Json,
    private val recordingChunkSync: RecordingChunkSync,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onPairResponse(webSocket: WebSocket, resp: PairResponsePayload?)
        fun onWelcome(welcome: WelcomePayload)
        fun onAuthError(webSocket: WebSocket, err: AuthErrorPayload?)
        fun onCommandResult(id: String, result: CommandResultPayload)
        fun onMetrics(metrics: SystemMetricsData)
        fun onObsState(obs: ObsStateData)
        fun onDiscordState(discord: DiscordVcStateData)
        fun onAudioRoutingState(routing: AudioRoutingStateData)
        fun onAudioBridgeState(bridge: AudioBridgeStateData)
        fun onCameraState(cam: CameraStateData)
        fun onClipboardUpdate(clip: ClipboardUpdateEventData)
        fun onClipboardImageOffer(offer: ClipboardImageOfferData)
        fun onClipboardImageAbort(abort: ClipboardImageAbortData)
        fun onClipboardImageAck(ack: ClipboardImageAckData)
        fun onAdbWirelessState(state: AdbWirelessStateData)
        fun onAdbWirelessSetEnabled(enabled: Boolean)
        fun onScreenShareState(state: ScreenShareStateData)
        fun onMicSetEnabled(enabled: Boolean)
        fun onCameraSetEnabled(enabled: Boolean)
    }

    fun route(webSocket: WebSocket, text: String) {
        try {
            val wire = json.decodeFromString<WireMessage>(text)
            when (wire.type) {
                "pair_response" -> {
                    val resp = wire.payload?.let { json.decodeFromJsonElement<PairResponsePayload>(it) }
                    callbacks.onPairResponse(webSocket, resp)
                }
                "welcome" -> {
                    val welcome = wire.payload?.let { json.decodeFromJsonElement<WelcomePayload>(it) }
                    if (welcome != null) {
                        callbacks.onWelcome(welcome)
                    }
                }
                "auth_error" -> {
                    val err = wire.payload?.let { json.decodeFromJsonElement<AuthErrorPayload>(it) }
                    callbacks.onAuthError(webSocket, err)
                }
                "pong" -> {
                    Log.d(TAG, "Received Pong")
                }
                "result" -> {
                    val result = wire.payload?.let { json.decodeFromJsonElement<CommandResultPayload>(it) }
                    if (result != null && wire.id != null) {
                        callbacks.onCommandResult(wire.id, result)
                    }
                }
                "event" -> {
                    val event = wire.payload?.let { json.decodeFromJsonElement<EventPayload>(it) } ?: return
                    routeEvent(event)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing wire message", e)
        }
    }

    private fun routeEvent(event: EventPayload) {
        val data = event.data ?: return
        when (event.eventType) {
            "system_metrics" -> {
                callbacks.onMetrics(json.decodeFromJsonElement(data))
            }
            "obs_state" -> {
                callbacks.onObsState(json.decodeFromJsonElement(data))
            }
            "discord_vc_state" -> {
                callbacks.onDiscordState(json.decodeFromJsonElement(data))
            }
            "audio_routing_state" -> {
                callbacks.onAudioRoutingState(json.decodeFromJsonElement(data))
            }
            "audio_bridge_state" -> {
                runCatching {
                    callbacks.onAudioBridgeState(json.decodeFromJsonElement(data))
                }.onFailure { Log.w(TAG, "Failed to parse audio_bridge_state event", it) }
            }
            "camera_state" -> {
                callbacks.onCameraState(json.decodeFromJsonElement(data))
            }
            "discord_recording_chunk" -> {
                recordingChunkSync.enqueueChunk(json.decodeFromJsonElement(data))
            }
            "notification_dismiss" -> {
                runCatching {
                    val dismissData = json.decodeFromJsonElement<NotificationDismissEventData>(data)
                    DeckNotificationListenerService.cancelNotification(dismissData.key)
                }.onFailure { Log.w(TAG, "Failed to parse notification_dismiss event", it) }
            }
            "notification_block_package" -> {
                runCatching {
                    val blockData = json.decodeFromJsonElement<NotificationBlockPackageEventData>(data)
                    NotificationFilterManager.getInstance(context).blockPackage(blockData.packageName)
                    Log.i(TAG, "Muted/blocked package via desktop action: ${blockData.packageName}")
                }.onFailure { Log.w(TAG, "Failed to parse notification_block_package event", it) }
            }
            "clipboard_update" -> {
                runCatching {
                    callbacks.onClipboardUpdate(json.decodeFromJsonElement(data))
                }.onFailure { Log.w(TAG, "Failed to parse clipboard_update event", it) }
            }
            "clipboard_image_offer" -> {
                runCatching {
                    callbacks.onClipboardImageOffer(json.decodeFromJsonElement(data))
                }.onFailure { Log.w(TAG, "Failed to parse clipboard_image_offer event", it) }
            }
            "clipboard_image_abort" -> {
                runCatching {
                    callbacks.onClipboardImageAbort(json.decodeFromJsonElement(data))
                }.onFailure { Log.w(TAG, "Failed to parse clipboard_image_abort event", it) }
            }
            "clipboard_image_ack" -> {
                runCatching {
                    callbacks.onClipboardImageAck(json.decodeFromJsonElement(data))
                }.onFailure { Log.w(TAG, "Failed to parse clipboard_image_ack event", it) }
            }
            "adb_wireless_state" -> {
                runCatching {
                    callbacks.onAdbWirelessState(json.decodeFromJsonElement(data))
                }.onFailure { Log.w(TAG, "Failed to parse adb_wireless_state event", it) }
            }
            "adb_wireless_set_enabled" -> {
                runCatching {
                    val req = json.decodeFromJsonElement<AdbWirelessSetEnabledEventData>(data)
                    callbacks.onAdbWirelessSetEnabled(req.enabled)
                }.onFailure { Log.w(TAG, "Failed to parse adb_wireless_set_enabled event", it) }
            }
            "screen_share_state" -> {
                runCatching {
                    callbacks.onScreenShareState(json.decodeFromJsonElement(data))
                }.onFailure { Log.w(TAG, "Failed to parse screen_share_state event", it) }
            }
            "mic_set_enabled" -> {
                runCatching {
                    val req = json.decodeFromJsonElement<RemoteToggleEventData>(data)
                    callbacks.onMicSetEnabled(req.enabled)
                }.onFailure { Log.w(TAG, "Failed to parse mic_set_enabled event", it) }
            }
            "camera_set_enabled" -> {
                runCatching {
                    val req = json.decodeFromJsonElement<RemoteToggleEventData>(data)
                    callbacks.onCameraSetEnabled(req.enabled)
                }.onFailure { Log.w(TAG, "Failed to parse camera_set_enabled event", it) }
            }
        }
    }

    companion object {
        private const val TAG = "ConnectionMsgRouter"
    }
}

package dev.desx.connection

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import dev.desx.audio.MicSourceMode
import dev.desx.audio.OggOpusStitcher
import dev.desx.audio.PhoneMicStreamer
import dev.desx.camera.CameraStreamClient
import dev.desx.camera.PhoneCameraStreamer
import dev.desx.notifications.DeckNotificationListenerService
import dev.desx.notifications.NotificationFilterManager
import androidx.lifecycle.LifecycleOwner
import dev.desx.model.*
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.*
import okio.ByteString.Companion.toByteString
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    AUTHENTICATING,
    CONNECTED,
    RECONNECTING,
    AUTH_FAILED
}

class DeckConnectionManager(
    private val context: android.content.Context,
    private val pairingManager: PairingManager,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
) {
    private val _syncedChunksCount = MutableStateFlow(0)
    val syncedChunksCount: StateFlow<Int> = _syncedChunksCount.asStateFlow()

    private val _lastSavedRecording = MutableStateFlow<String?>(null)
    val lastSavedRecording: StateFlow<String?> = _lastSavedRecording.asStateFlow()

    private data class TlsDeckState(
        val deck: PairedDeck? = null,
        val pendingFingerprint: String? = null
    )

    private val tlsDeckState = AtomicReference(TlsDeckState())

    private val pinnedTrustManager = TlsPinningTrustManager {
        val snap = tlsDeckState.get()
        snap.deck?.certFingerprintSha256 ?: snap.pendingFingerprint
    }
    private val sslContext = TlsPinningTrustManager.createSslContext(pinnedTrustManager)

    private val client = OkHttpClient.Builder()
        .sslSocketFactory(sslContext.socketFactory, pinnedTrustManager)
        .hostnameVerifier(TlsPinningTrustManager.AllowAllHostnameVerifier)
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    private var activeWebSocket: WebSocket? = null
    private val chunkSaveMutex = Mutex()

    private val _status = MutableStateFlow(ConnectionStatus.DISCONNECTED)
    val status: StateFlow<ConnectionStatus> = _status.asStateFlow()

    private val _lastErrorMessage = MutableStateFlow<String?>(null)
    val lastErrorMessage: StateFlow<String?> = _lastErrorMessage.asStateFlow()

    private val _connectedHost = MutableStateFlow<String?>(null)
    val connectedHost: StateFlow<String?> = _connectedHost.asStateFlow()

    private val _capabilities = MutableStateFlow<List<String>>(emptyList())
    val capabilities: StateFlow<List<String>> = _capabilities.asStateFlow()

    private val _liveMetrics = MutableStateFlow<SystemMetricsData?>(null)
    val liveMetrics: StateFlow<SystemMetricsData?> = _liveMetrics.asStateFlow()

    private val _obsState = MutableStateFlow<ObsStateData?>(null)
    val obsState: StateFlow<ObsStateData?> = _obsState.asStateFlow()

    private val _discordState = MutableStateFlow<DiscordVcStateData?>(null)
    val discordState: StateFlow<DiscordVcStateData?> = _discordState.asStateFlow()

    private val _audioRoutingState = MutableStateFlow(AudioRoutingStateData())
    val audioRoutingState: StateFlow<AudioRoutingStateData> = _audioRoutingState.asStateFlow()

    private val _adbWirelessState = MutableStateFlow(AdbWirelessStateData())
    val adbWirelessState: StateFlow<AdbWirelessStateData> = _adbWirelessState.asStateFlow()

    private val _screenShareState = MutableStateFlow(ScreenShareStateData())
    val screenShareState: StateFlow<ScreenShareStateData> = _screenShareState.asStateFlow()

    private val _micError = MutableStateFlow<String?>(null)
    val micError: StateFlow<String?> = _micError.asStateFlow()

    val phoneMicStreamer = PhoneMicStreamer(
        context,
        onAudioChunk = { bytes, offset, length -> sendAudioChunk(bytes, offset, length) },
        onCaptureStalled = { message ->
            scope.launch {
                stopPhoneMic()
                reportMicError(message)
            }
        }
    )
    val isMicStreaming: StateFlow<Boolean> = phoneMicStreamer.isStreamingFlow
    val micLevel: StateFlow<Float> = phoneMicStreamer.micLevel
    val micSourceMode: StateFlow<MicSourceMode> = phoneMicStreamer.currentSourceMode
    val micGain: StateFlow<Float> = phoneMicStreamer.gainFactor
    val isNoiseSuppressionEnabled: StateFlow<Boolean> = phoneMicStreamer.isNoiseSuppressionEnabled
    val isEchoCancellationEnabled: StateFlow<Boolean> = phoneMicStreamer.isEchoCancellationEnabled
    val isNoiseGateEnabled: StateFlow<Boolean> = phoneMicStreamer.isNoiseGateEnabled

    fun setMicSourceMode(mode: MicSourceMode) {
        val changed = phoneMicStreamer.setSourceMode(mode)
        if (changed && micWanted && phoneMicStreamer.isLive() && _status.value == ConnectionStatus.CONNECTED) {
            val generation = micGeneration.incrementAndGet()
            scope.launch {
                if (micGeneration.get() != generation) return@launch
                phoneMicStreamer.restartForSourceMode {
                    micGeneration.get() == generation && micWanted
                }
            }
        }
    }

    fun setMicGain(gain: Float) {
        phoneMicStreamer.setGainFactor(gain)
    }

    fun setNoiseSuppression(enabled: Boolean) {
        phoneMicStreamer.setNoiseSuppression(enabled)
    }

    fun setEchoCancellation(enabled: Boolean) {
        phoneMicStreamer.setEchoCancellation(enabled)
    }

    fun setNoiseGate(enabled: Boolean) {
        phoneMicStreamer.setNoiseGate(enabled)
    }

    private val _cameraState = MutableStateFlow(CameraStateData())
    val cameraState: StateFlow<CameraStateData> = _cameraState.asStateFlow()

    private val _cameraError = MutableStateFlow<String?>(null)
    val cameraError: StateFlow<String?> = _cameraError.asStateFlow()

    val cameraStreamClient = CameraStreamClient(
        onConnected = { Log.i(TAG, "Camera stream socket connected and verified") },
        onDisconnected = { reason ->
            if (reason != null) {
                Log.w(TAG, "Camera stream disconnected: $reason")
                _cameraError.value = reason
            }
        },
        sslSocketFactoryProvider = {
            val snap = tlsDeckState.get()
            if (snap.deck?.certFingerprintSha256 != null || snap.pendingFingerprint != null) {
                sslContext.socketFactory
            } else {
                null
            }
        }
    )

    val phoneCameraStreamer = PhoneCameraStreamer(
        context,
        onH264Chunk = { bytes, offset, length ->
            cameraStreamClient.sendH264Chunk(bytes, offset, length)
        },
        onError = { msg ->
            _cameraError.value = msg
        }
    )

    val isCameraStreaming: StateFlow<Boolean> = phoneCameraStreamer.isStreamingFlow
    val isCameraTorchEnabled: StateFlow<Boolean> = phoneCameraStreamer.isTorchEnabledFlow
    val cameraLensFacing: StateFlow<Int> = phoneCameraStreamer.lensFacingFlow
    val cameraZoomRatio: StateFlow<Float> = phoneCameraStreamer.zoomRatioFlow

    private var reconnectAttempt = 0
    private var reconnectJob: Job? = null
    @Volatile private var isUserInitiatedDisconnect = false

    val currentDeck: PairedDeck? get() = tlsDeckState.get().deck
    val isUserDisconnected: Boolean get() = isUserInitiatedDisconnect
    var onConnectionDroppedListener: (() -> Unit)? = null

    fun resetUserDisconnect() {
        isUserInitiatedDisconnect = false
    }

    @Volatile private var vcAbsentSinceMs = -1L
    @Volatile private var vcReconcileSent = false
    @Volatile private var micStartedAtMs = -1L
    @Volatile private var micWanted = false
    private val micGeneration = AtomicLong(0)

    private data class PendingCommand(
        val action: String,
        val callback: (CommandResultPayload) -> Unit,
        val timeoutJob: Job
    )

    private val pendingCommandCallbacks = ConcurrentHashMap<String, PendingCommand>()

    companion object {
        private const val TAG = "DeckConnection"
        private val BACKOFF_DELAYS_MS = listOf(1000L, 2000L, 4000L, 8000L, 15000L, 30000L)
        private const val VC_LEAVE_GRACE_MS = 10_000L
        private const val MIC_STATE_STALE_MS = 5_000L
        // Accepts new UUID-suffixed session IDs (vc_<secs>_<uuid32>) and legacy vc_<secs> during transition.
        private val RECORDING_SESSION_ID_REGEX = Regex("^vc_[0-9]{1,20}(?:_[0-9a-f]{32})?$")

        internal fun isValidRecordingSessionId(sessionId: String): Boolean {
            return RECORDING_SESSION_ID_REGEX.matches(sessionId)
        }

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val v = b.toInt() and 0xFF
                sb.append("0123456789abcdef"[v ushr 4])
                sb.append("0123456789abcdef"[v and 0x0F])
            }
            return sb.toString()
        }
    }

    private var isPairingSession = false
    private var pendingPairingToken: String? = null

    fun connect(deck: PairedDeck, isPairing: Boolean = false, pairingToken: String? = null) {
        isUserInitiatedDisconnect = false
        tlsDeckState.set(TlsDeckState(deck = deck, pendingFingerprint = deck.certFingerprintSha256))
        isPairingSession = isPairing
        pendingPairingToken = pairingToken
        _lastErrorMessage.value = null
        reconnectAttempt = 0
        reconnectJob?.cancel()

        vcAbsentSinceMs = -1L
        vcReconcileSent = false
        micStartedAtMs = -1L
        micWanted = false
        micGeneration.incrementAndGet()

        initiateConnection(deck)
    }

    private fun initiateConnection(deck: PairedDeck) {
        _status.value = if (reconnectAttempt == 0) ConnectionStatus.CONNECTING else ConnectionStatus.RECONNECTING

        val effectiveEndpoint = deck.lastKnownEndpoint
        if (!DiscoveredDeck.isValidEndpoint(effectiveEndpoint)) {
            val msg = "Invalid host endpoint '$effectiveEndpoint'; waiting for LAN discovery"
            Log.w(TAG, msg)
            _lastErrorMessage.value = msg
            handleDisconnect(null)
            return
        }

        val wsUrl = if (effectiveEndpoint.startsWith("wss://")) {
            effectiveEndpoint
        } else if (effectiveEndpoint.startsWith("ws://")) {
            "wss://${effectiveEndpoint.removePrefix("ws://")}"
        } else {
            "wss://$effectiveEndpoint"
        }

        Log.i(TAG, "Connecting to $wsUrl (attempt: $reconnectAttempt, pairing: $isPairingSession)")

        val request = try {
            Request.Builder()
                .url(wsUrl)
                .build()
        } catch (e: IllegalArgumentException) {
            val msg = "Malformed WebSocket URL '$wsUrl': ${e.message}"
            Log.w(TAG, msg, e)
            _lastErrorMessage.value = msg
            handleDisconnect(null)
            return
        }

        val oldSocket = activeWebSocket
        activeWebSocket = null
        try {
            oldSocket?.cancel()
        } catch (_: Exception) {}

        reconnectJob?.cancel()
        reconnectJob = null

        activeWebSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== activeWebSocket) {
                    Log.d(TAG, "Ignoring onOpen for obsolete socket")
                    webSocket.cancel()
                    return
                }
                Log.i(TAG, "WebSocket opened with ${deck.deviceName}")
                _status.value = ConnectionStatus.AUTHENTICATING
                reconnectJob?.cancel()
                reconnectJob = null
                reconnectAttempt = 0

                if (isPairingSession && !pendingPairingToken.isNullOrBlank()) {
                    Log.i(TAG, "Sending pair_request handshake")
                    val pairRequest = WireMessage(
                        type = "pair_request",
                        id = UUID.randomUUID().toString(),
                        payload = json.encodeToJsonElement(
                            PairRequestPayload(
                                pairingToken = pendingPairingToken!!,
                                deviceId = pairingManager.clientDeviceId,
                                deviceName = "${Build.MANUFACTURER} ${Build.MODEL}"
                            )
                        )
                    )
                    webSocket.send(json.encodeToString(pairRequest))
                } else {
                    // Send standard Hello Handshake
                    val hello = WireMessage(
                        type = "hello",
                        id = UUID.randomUUID().toString(),
                        payload = json.encodeToJsonElement(
                            HelloPayload(
                                protocolVersion = CURRENT_PROTOCOL_VERSION,
                                deviceId = pairingManager.clientDeviceId,
                                clientName = "${Build.MANUFACTURER} ${Build.MODEL}",
                                authToken = deck.authToken
                            )
                        )
                    )
                    webSocket.send(json.encodeToString(hello))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== activeWebSocket) return
                handleIncomingMessage(webSocket, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== activeWebSocket) return
                Log.i(TAG, "Server closing: $code / $reason")
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== activeWebSocket) {
                    Log.d(TAG, "Ignoring onClosed for obsolete socket")
                    return
                }
                Log.i(TAG, "Connection closed cleanly: $code")
                handleDisconnect(webSocket)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== activeWebSocket) {
                    Log.d(TAG, "Ignoring onFailure for obsolete socket: ${t.message}")
                    return
                }
                Log.w(TAG, "WebSocket failure: ${t.message}")
                val isTlsCertError = t is java.security.cert.CertificateException || t.cause is java.security.cert.CertificateException
                if (isPairingSession) {
                    val detail = if (isTlsCertError) "Certificate verification failed: ${t.localizedMessage ?: t.message}"
                    else "Connection failed: ${t.localizedMessage ?: t.message ?: "TLS or network error"}"
                    _lastErrorMessage.value = detail
                } else if (isTlsCertError) {
                    _lastErrorMessage.value = "TLS Certificate error: ${t.localizedMessage ?: t.message}"
                    _status.value = ConnectionStatus.AUTH_FAILED
                }
                handleDisconnect(webSocket)
            }
        })
    }

    private fun handleIncomingMessage(webSocket: WebSocket, text: String) {
        try {
            val wire = json.decodeFromString<WireMessage>(text)
            when (wire.type) {
                "pair_response" -> {
                    val resp = wire.payload?.let { json.decodeFromJsonElement<PairResponsePayload>(it) }
                    if (resp != null && resp.status == "approved") {
                        Log.i(TAG, "Pairing approved, received permanent token")
                        isPairingSession = false
                        pendingPairingToken = null
                        val updatedState = tlsDeckState.updateAndGet { snap ->
                            val active = snap.deck
                            if (active != null) {
                                val updatedDeck = active.copy(
                                    authToken = resp.permanentToken,
                                    certFingerprintSha256 = active.certFingerprintSha256 ?: snap.pendingFingerprint
                                )
                                TlsDeckState(deck = updatedDeck, pendingFingerprint = updatedDeck.certFingerprintSha256)
                            } else {
                                snap
                            }
                        }
                        updatedState.deck?.let { pairingManager.updatePairedDeck(it) }
                    } else {
                        Log.e(TAG, "Pairing rejected by daemon: ${resp?.status}")
                        _lastErrorMessage.value = "Pairing rejected by daemon: ${resp?.status ?: "denied"}"
                        _status.value = ConnectionStatus.AUTH_FAILED
                        isPairingSession = false
                        pendingPairingToken = null
                        webSocket.close(1000, "Pairing rejected")
                    }
                }
                "welcome" -> {
                    val welcome = wire.payload?.let { json.decodeFromJsonElement<WelcomePayload>(it) }
                    if (welcome != null) {
                        _status.value = ConnectionStatus.CONNECTED
                        _connectedHost.value = welcome.hostname
                        _capabilities.value = welcome.capabilities
                        reconnectJob?.cancel()
                        reconnectJob = null
                        reconnectAttempt = 0
                        Log.i(TAG, "Authenticated with ${welcome.hostname}, capabilities: ${welcome.capabilities}")
                    }
                }
                "auth_error" -> {
                    val err = wire.payload?.let { json.decodeFromJsonElement<AuthErrorPayload>(it) }
                    Log.e(TAG, "Authentication failed: ${err?.code} - ${err?.message}")
                    _lastErrorMessage.value = err?.message ?: "Authentication failed: ${err?.code}"
                    _status.value = ConnectionStatus.AUTH_FAILED
                    isPairingSession = false
                    pendingPairingToken = null
                    failPendingCallbacks("Authentication failed: ${err?.message}")
                    webSocket.close(1000, "Auth failed")
                }
                "pong" -> {
                    Log.d(TAG, "Received Pong")
                }
                "result" -> {
                    val result = wire.payload?.let { json.decodeFromJsonElement<CommandResultPayload>(it) }
                    if (result != null && wire.id != null) {
                        val pending = pendingCommandCallbacks.remove(wire.id)
                        pending?.timeoutJob?.cancel()
                        pending?.callback?.invoke(result)
                    }
                }
                "event" -> {
                    val event = wire.payload?.let { json.decodeFromJsonElement<EventPayload>(it) }
                    if (event?.eventType == "system_metrics" && event.data != null) {
                        val metrics = json.decodeFromJsonElement<SystemMetricsData>(event.data)
                        _liveMetrics.value = metrics
                    } else if (event?.eventType == "obs_state" && event.data != null) {
                        val obs = json.decodeFromJsonElement<ObsStateData>(event.data)
                        _obsState.value = obs
                    } else if (event?.eventType == "discord_vc_state" && event.data != null) {
                        val discord = json.decodeFromJsonElement<DiscordVcStateData>(event.data)
                        if (_discordState.value?.isRecording != true && discord.isRecording) {
                            _syncedChunksCount.value = 0
                            _lastSavedRecording.value = null
                        }
                        reconcileDiscordState(discord)
                        _discordState.value = discord
                    } else if (event?.eventType == "audio_routing_state" && event.data != null) {
                        val routing = json.decodeFromJsonElement<AudioRoutingStateData>(event.data)
                        _audioRoutingState.value = routing
                    } else if (event?.eventType == "camera_state" && event.data != null) {
                        val cam = json.decodeFromJsonElement<CameraStateData>(event.data)
                        _cameraState.value = cam
                    } else if (event?.eventType == "discord_recording_chunk" && event.data != null) {
                        val chunk = json.decodeFromJsonElement<DiscordRecordingChunkData>(event.data)
                        scope.launch(Dispatchers.IO) {
                            try {
                                chunkSaveMutex.withLock {
                                    saveRecordingChunk(chunk)
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "Failed to process recording chunk asynchronously", e)
                            }
                        }
                    } else if (event?.eventType == "notification_dismiss" && event.data != null) {
                        try {
                            val dismissData = json.decodeFromJsonElement<NotificationDismissEventData>(event.data)
                            DeckNotificationListenerService.cancelNotification(dismissData.key)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse notification_dismiss event", e)
                        }
                    } else if (event?.eventType == "notification_block_package" && event.data != null) {
                        try {
                            val blockData = json.decodeFromJsonElement<NotificationBlockPackageEventData>(event.data)
                            NotificationFilterManager.getInstance(context).blockPackage(blockData.packageName)
                            Log.i(TAG, "Muted/blocked package via desktop action: ${blockData.packageName}")
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse notification_block_package event", e)
                        }
                    } else if (event?.eventType == "clipboard_update" && event.data != null) {
                        try {
                            val clipData = json.decodeFromJsonElement<ClipboardUpdateEventData>(event.data)
                            onClipboardUpdateListener?.invoke(clipData)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse clipboard_update event", e)
                        }
                    } else if (event?.eventType == "adb_wireless_state" && event.data != null) {
                        try {
                            val adbState = json.decodeFromJsonElement<AdbWirelessStateData>(event.data)
                            _adbWirelessState.value = adbState
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse adb_wireless_state event", e)
                        }
                    } else if (event?.eventType == "adb_wireless_set_enabled" && event.data != null) {
                        try {
                            val req = json.decodeFromJsonElement<AdbWirelessSetEnabledEventData>(event.data)
                            onAdbWirelessSetEnabledListener?.invoke(req.enabled)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse adb_wireless_set_enabled event", e)
                        }
                    } else if (event?.eventType == "screen_share_state" && event.data != null) {
                        try {
                            val screenState = json.decodeFromJsonElement<ScreenShareStateData>(event.data)
                            _screenShareState.value = screenState
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse screen_share_state event", e)
                        }
                    } else if (event?.eventType == "mic_set_enabled" && event.data != null) {
                        try {
                            val req = json.decodeFromJsonElement<RemoteToggleEventData>(event.data)
                            onMicSetEnabledListener?.invoke(req.enabled)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse mic_set_enabled event", e)
                        }
                    } else if (event?.eventType == "camera_set_enabled" && event.data != null) {
                        try {
                            val req = json.decodeFromJsonElement<RemoteToggleEventData>(event.data)
                            onCameraSetEnabledListener?.invoke(req.enabled)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to parse camera_set_enabled event", e)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing wire message", e)
        }
    }

    /**
     * Defensive mirror of the daemon's Discord reconciliation. The daemon owns the
     * authoritative stop (it has a 10s grace period); this guarantees the phone's
     * own AudioRecord is released even if that never arrives.
     */
    private fun reconcileDiscordState(state: DiscordVcStateData) {
        val now = SystemClock.elapsedRealtime()

        // Authoritative: the daemon reports capture off. Honour it once the local
        // start has had time to reach the daemon (events arrive about every 3s).
        if (!state.isMicActive && phoneMicStreamer.isLive()) {
            val startedAt = micStartedAtMs
            if (startedAt >= 0 && now - startedAt > MIC_STATE_STALE_MS) {
                Log.i(TAG, "Daemon reports mic inactive; releasing local capture")
                micWanted = false
                micGeneration.incrementAndGet()
                micStartedAtMs = -1L
                phoneMicStreamer.stopStreaming()
            }
        }

        if (state.inVc) {
            vcAbsentSinceMs = -1L
            vcReconcileSent = false
            return
        }

        if (vcAbsentSinceMs < 0L) {
            vcAbsentSinceMs = now
            return
        }
        if (vcReconcileSent || now - vcAbsentSinceMs < VC_LEAVE_GRACE_MS) return

        vcReconcileSent = true
        Log.i(TAG, "Discord VC ended; defensively stopping phone mic and VC recording")
        if (phoneMicStreamer.isLive()) {
            micWanted = false
            micGeneration.incrementAndGet()
            micStartedAtMs = -1L
            phoneMicStreamer.stopStreaming()
        }
        if (state.isMicActive) sendCommand("discord_mic_stop")
        if (state.isRecording) sendCommand("discord_record_stop")
    }

    private suspend fun saveRecordingChunk(chunk: DiscordRecordingChunkData) {
        try {
            if (!isValidRecordingSessionId(chunk.sessionId) || chunk.chunkIndex < 0) {
                Log.w(TAG, "Rejected recording chunk with invalid session_id or chunk_index")
                return
            }
            val cacheBase = java.io.File(context.cacheDir, "recording_chunks")
            val sessionDir = java.io.File(cacheBase, chunk.sessionId)
            if (sessionDir.canonicalFile.parentFile != cacheBase.canonicalFile) {
                Log.w(TAG, "Rejected recording chunk escaping cache base directory")
                return
            }

            // Lightweight completion marker emitted when all chunks were already sent before stop.
            if (chunk.isLast && chunk.dataB64.isEmpty()) {
                stitchSessionChunks(sessionDir, chunk.sessionId, chunk.chunkIndex + 1)
                return
            }

            val decoded = android.util.Base64.decode(chunk.dataB64, android.util.Base64.DEFAULT)
            val actualSha = sha256Hex(decoded)
            val expectedSha = chunk.sha256?.lowercase()
            if (expectedSha != null && expectedSha != actualSha) {
                Log.e(
                    TAG,
                    "SHA-256 mismatch for chunk ${chunk.chunkIndex} of ${chunk.sessionId}; withholding ack"
                )
                return
            }

            sessionDir.mkdirs()
            val chunkFile = java.io.File(sessionDir, "chunk_${String.format("%04d", chunk.chunkIndex)}.opus")
            chunkFile.writeBytes(decoded)

            val newCount = chunk.chunkIndex + 1
            if (newCount > _syncedChunksCount.value) {
                _syncedChunksCount.value = newCount
            }
            Log.i(TAG, "Saved recording chunk ${chunk.chunkIndex} to ${chunkFile.absolutePath}")

            // Send SHA-256 verified acknowledgment to desktop daemon to trigger desktop cleanup
            val ackParams = buildJsonObject {
                put("session_id", chunk.sessionId)
                put("chunk_index", chunk.chunkIndex)
                put("sha256", actualSha)
            }
            sendCommand("discord_chunk_ack", ackParams)

            if (chunk.isLast) {
                stitchSessionChunks(sessionDir, chunk.sessionId, newCount)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save recording chunk", e)
        }
    }

    private fun stitchSessionChunks(sessionDir: java.io.File, sessionId: String, expectedCount: Int) {
        val chunkFiles = sessionDir.listFiles { _, name -> name.endsWith(".opus") }?.toList() ?: emptyList()
        val (success, path) = OggOpusStitcher.stitchToRecordings(context, sessionId, chunkFiles)
        if (success) {
            _lastSavedRecording.value = "Call saved to $path ($expectedCount chunks)"
            Log.i(TAG, "Call recording stitched and saved to $path")
        } else {
            _lastSavedRecording.value = "Failed to stitch recording: $path"
            Log.e(TAG, "Stitching error: $path")
        }
    }

    private fun failPendingCallbacks(reason: String) {
        val callbacks = pendingCommandCallbacks.toMap()
        pendingCommandCallbacks.clear()
        callbacks.forEach { (_, pending) ->
            pending.timeoutJob.cancel()
            try {
                pending.callback.invoke(
                    CommandResultPayload(false, pending.action, reason)
                )
            } catch (e: Exception) {
                Log.e(TAG, "Error notifying pending callback", e)
            }
        }
    }

    private fun handleDisconnect(sourceSocket: WebSocket? = null) {
        if (sourceSocket != null && sourceSocket !== activeWebSocket) {
            return
        }
        val intentional = isUserInitiatedDisconnect
        activeWebSocket = null
        reconnectJob?.cancel()
        reconnectJob = null
        vcAbsentSinceMs = -1L
        vcReconcileSent = false
        micStartedAtMs = -1L
        micWanted = false
        micGeneration.incrementAndGet()

        failPendingCallbacks("Connection lost")
        _liveMetrics.value = null
        _obsState.value = null
        _discordState.value = null
        phoneMicStreamer.stopStreaming()
        if (intentional) {
            _status.value = ConnectionStatus.DISCONNECTED
            return
        }

        if (_status.value == ConnectionStatus.AUTH_FAILED) {
            return
        }

        if (isPairingSession) {
            Log.w(TAG, "Pairing connection disconnected or failed; failing fast without reconnect backoff")
            isPairingSession = false
            pendingPairingToken = null
            _status.value = ConnectionStatus.AUTH_FAILED
            return
        }

        _status.value = ConnectionStatus.RECONNECTING
        onConnectionDroppedListener?.invoke()
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        val deck = tlsDeckState.get().deck ?: return
        if (isUserInitiatedDisconnect) return
        reconnectJob?.cancel()

        val delayMs = BACKOFF_DELAYS_MS.getOrElse(reconnectAttempt) { BACKOFF_DELAYS_MS.last() }
        reconnectAttempt++

        Log.i(TAG, "Scheduling reconnect attempt $reconnectAttempt in ${delayMs}ms")

        reconnectJob = scope.launch {
            delay(delayMs)
            if (!isUserInitiatedDisconnect && _status.value != ConnectionStatus.CONNECTED && activeWebSocket == null) {
                initiateConnection(deck)
            }
        }
    }

    fun sendCommand(
        action: String,
        params: JsonObject? = null,
        onResult: ((CommandResultPayload) -> Unit)? = null
    ) {
        val ws = activeWebSocket
        if (_status.value != ConnectionStatus.CONNECTED || ws == null) {
            onResult?.invoke(CommandResultPayload(false, action, "Not connected to daemon"))
            return
        }

        val cmdId = "cmd-${UUID.randomUUID()}"
        if (onResult != null) {
            val timeoutJob = scope.launch {
                delay(10_000L)
                val expired = pendingCommandCallbacks.remove(cmdId)
                expired?.callback?.invoke(
                    CommandResultPayload(false, action, "Command timed out after 10s")
                )
            }
            pendingCommandCallbacks[cmdId] = PendingCommand(action, onResult, timeoutJob)
        }

        val cmd = WireMessage(
            type = "command",
            id = cmdId,
            payload = json.encodeToJsonElement(
                CommandPayload(action = action, params = params)
            )
        )

        ws.send(json.encodeToString(cmd))
    }

    fun killProcess(pid: Long, force: Boolean = false, onResult: ((CommandResultPayload) -> Unit)? = null) {
        val params = buildJsonObject {
            put("pid", pid)
            put("force", force)
        }
        sendCommand("process_kill", params, onResult)
    }

    fun setObsScene(scene: String, onResult: ((CommandResultPayload) -> Unit)? = null) {
        val params = buildJsonObject { put("scene", scene) }
        sendCommand("obs_set_scene", params, onResult)
    }

    fun toggleObsRecord(onResult: ((CommandResultPayload) -> Unit)? = null) {
        sendCommand("obs_toggle_record", null, onResult)
    }

    fun toggleObsVirtualCam(onResult: ((CommandResultPayload) -> Unit)? = null) {
        sendCommand("obs_toggle_virtual_cam", null, onResult)
    }

    fun toggleObsWindow(onResult: ((CommandResultPayload) -> Unit)? = null) {
        sendCommand("obs_toggle_window", null, onResult)
    }

    fun toggleObsSource(scene: String, itemId: Long, enabled: Boolean, onResult: ((CommandResultPayload) -> Unit)? = null) {
        val params = buildJsonObject {
            put("scene", scene)
            put("item_id", itemId)
            put("enabled", enabled)
        }
        sendCommand("obs_toggle_source", params, onResult)
    }

    fun sendNotificationPost(payload: NotificationPostPayload) {
        if (_status.value != ConnectionStatus.CONNECTED) return
        sendCommand(
            action = "notification_post",
            params = json.encodeToJsonElement(payload).jsonObject
        )
    }

    fun sendNotificationRemove(payload: NotificationRemovePayload) {
        if (_status.value != ConnectionStatus.CONNECTED) return
        sendCommand(
            action = "notification_remove",
            params = json.encodeToJsonElement(payload).jsonObject
        )
    }

    var onClipboardUpdateListener: ((ClipboardUpdateEventData) -> Unit)? = null
    var onAdbWirelessSetEnabledListener: ((Boolean) -> Unit)? = null
    var onMicSetEnabledListener: ((Boolean) -> Unit)? = null
    var onCameraSetEnabledListener: ((Boolean) -> Unit)? = null

    fun sendAdbWirelessConnect(onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        sendCommand("adb_wireless_connect", buildJsonObject {}) { result ->
            onOutcome?.invoke(result.success, result.message)
        }
    }

    fun sendAdbWirelessDisconnect(onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        sendCommand("adb_wireless_disconnect", buildJsonObject {}) { result ->
            onOutcome?.invoke(result.success, result.message)
        }
    }

    fun queryAdbWirelessState() {
        if (_status.value != ConnectionStatus.CONNECTED) return
        sendCommand("adb_wireless_get_state", null) { result ->
            if (result.success) {
                runCatching {
                    _adbWirelessState.value = json.decodeFromString(AdbWirelessStateData.serializer(), result.message)
                }
            }
        }
    }

    fun sendAdbWirelessReport(enabled: Boolean, permissionGranted: Boolean, error: String? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) return
        val payload = AdbWirelessReportPayload(
            enabled = enabled,
            permissionGranted = permissionGranted,
            error = error
        )
        sendCommand("adb_wireless_report", json.encodeToJsonElement(payload).jsonObject)
    }

    fun sendAdbWirelessPair(pairingCode: String, onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        val payload = AdbWirelessPairPayload(pairingCode = pairingCode.trim())
        sendCommand("adb_wireless_pair", json.encodeToJsonElement(payload).jsonObject) { result ->
            onOutcome?.invoke(result.success, result.message)
        }
    }

    fun startScreenShare(
        params: ScreenShareStartParams = ScreenShareStartParams(),
        onOutcome: ((Boolean, String) -> Unit)? = null
    ) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        sendCommand("screen_share_start", json.encodeToJsonElement(params).jsonObject) { result ->
            onOutcome?.invoke(result.success, result.message)
        }
    }

    fun stopScreenShare(onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        sendCommand("screen_share_stop", buildJsonObject {}) { result ->
            onOutcome?.invoke(result.success, result.message)
        }
    }

    fun queryScreenShareState() {
        if (_status.value != ConnectionStatus.CONNECTED) return
        sendCommand("screen_share_get_state", null) { result ->
            if (result.success) {
                runCatching {
                    _screenShareState.value = json.decodeFromString(ScreenShareStateData.serializer(), result.message)
                }
            }
        }
    }

    fun sendClipboard(text: String, onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        val params = buildJsonObject {
            put("text", text)
            put("timestamp", System.currentTimeMillis())
        }
        sendCommand("clipboard_set", params) { result ->
            onOutcome?.invoke(result.success, result.message)
        }
    }

    fun queryDesktopClipboard(onOutcome: (Boolean, String) -> Unit) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome.invoke(false, "Not connected to desktop")
            return
        }
        sendCommand("clipboard_get", null) { result ->
            if (!result.success) {
                onOutcome.invoke(false, result.message)
                return@sendCommand
            }
            val text = result.data?.let {
                runCatching { json.decodeFromJsonElement<ClipboardGetResult>(it).text }.getOrNull()
            } ?: result.message
            onOutcome.invoke(true, text)
        }
    }

    fun sendAudioChunk(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        val ws = activeWebSocket ?: return
        ws.send(bytes.toByteString(offset, length))
    }

    fun toggleDiscordRecord(onResult: ((CommandResultPayload) -> Unit)? = null) {
        val isCurrentlyRecording = _discordState.value?.isRecording == true
        if (!isCurrentlyRecording) {
            _syncedChunksCount.value = 0
            _lastSavedRecording.value = null
        }
        sendCommand("discord_record_toggle", null, onResult)
    }

    fun reportMicError(message: String) {
        _micError.value = message
    }

    fun clearMicError() {
        _micError.value = null
    }

    /**
     * Starts the phone microphone transactionally: the daemon must accept
     * `discord_mic_start` before any local capture begins, and every failure
     * undoes the other side.
     */
    fun startPhoneMic(onOutcome: (Boolean, String) -> Unit) {
        val fail = { message: String ->
            micWanted = false
            _micError.value = message
            onOutcome(false, message)
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            fail("Microphone permission required")
            return
        }
        if (_status.value != ConnectionStatus.CONNECTED || activeWebSocket == null) {
            fail("Not connected to daemon")
            return
        }
        if (phoneMicStreamer.isLive()) {
            micWanted = true
            _micError.value = null
            onOutcome(true, "Microphone already active")
            return
        }

        micWanted = true
        val generation = micGeneration.incrementAndGet()

        sendCommand("discord_mic_start") { result ->
            // A newer start/stop owns the state; never act on a stale result.
            if (micGeneration.get() != generation) return@sendCommand

            if (!result.success) {
                sendCommand("discord_mic_stop")
                fail(result.message)
                return@sendCommand
            }

            scope.launch {
                if (micGeneration.get() != generation) return@launch
                val started = phoneMicStreamer.startStreaming {
                    micGeneration.get() == generation && micWanted
                }
                if (started && micGeneration.get() == generation) {
                    micStartedAtMs = SystemClock.elapsedRealtime()
                    _micError.value = null
                    onOutcome(true, result.message)
                } else if (micGeneration.get() != generation) {
                    phoneMicStreamer.stopStreaming()
                } else {
                    sendCommand("discord_mic_stop")
                    fail("Microphone permission required or local capture failed")
                }
            }
        }
    }

    fun stopPhoneMic(onResult: ((CommandResultPayload) -> Unit)? = null) {
        micWanted = false
        micGeneration.incrementAndGet()
        micStartedAtMs = -1L
        if (phoneMicStreamer.isLive()) {
            phoneMicStreamer.stopStreaming()
        }
        _micError.value = null
        sendCommand("discord_mic_stop", null, onResult)
    }

    fun toggleAutoAudioRouting(enabled: Boolean? = null, onResult: ((CommandResultPayload) -> Unit)? = null) {
        val params = enabled?.let { buildJsonObject { put("enabled", it) } }
        sendCommand("audio_auto_route_toggle", params, onResult)
    }

    fun routeToBluetoothNow(onResult: ((CommandResultPayload) -> Unit)? = null) {
        sendCommand("audio_route_bluetooth_now", null, onResult)
    }

    fun routeToAudioDeviceNow(onResult: ((CommandResultPayload) -> Unit)? = null) {
        sendCommand("audio_route_bluetooth_now", null, onResult)
    }

    fun refreshAudioRoutingState(onResult: ((CommandResultPayload) -> Unit)? = null) {
        sendCommand("audio_auto_route_get_state", null, onResult)
    }

    fun reportCameraError(message: String) {
        _cameraError.value = message
    }

    fun clearCameraError() {
        _cameraError.value = null
    }

    fun startCamera(lifecycleOwner: LifecycleOwner, onOutcome: ((Boolean, String) -> Unit)? = null) {
        val fail = { msg: String ->
            _cameraError.value = msg
            onOutcome?.invoke(false, msg)
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            fail("Camera permission required")
            return
        }
        if (_status.value != ConnectionStatus.CONNECTED || activeWebSocket == null) {
            fail("Not connected to daemon")
            return
        }
        if (phoneCameraStreamer.isStreamingFlow.value) {
            onOutcome?.invoke(true, "Camera already active")
            return
        }

        val deck = tlsDeckState.get().deck
        if (deck == null) {
            fail("No active host paired")
            return
        }

        val host = DiscoveredDeck.extractHost(deck.lastKnownEndpoint)
        if (host == null) {
            fail("Invalid daemon endpoint: ${deck.lastKnownEndpoint}")
            return
        }

        val startParams = buildJsonObject {
            put("resolution", "1920x1080")
            put("fps", 30)
            put("port", 8766)
        }

        sendCommand("camera_start", startParams) { result ->
            if (!result.success) {
                fail(result.message)
                return@sendCommand
            }

            scope.launch {
                val token = try {
                    val parsed = json.decodeFromString<CameraStartResult>(result.message)
                    parsed.sessionToken
                } catch (e: Exception) {
                    result.message.substringAfter("session_token\":\"").substringBefore("\"")
                }

                val streamPort = try {
                    val parsed = json.decodeFromString<CameraStartResult>(result.message)
                    parsed.streamPort
                } catch (e: Exception) {
                    8766
                }

                Log.i(TAG, "Connecting to camera ingestion at $host:$streamPort...")
                val connected = cameraStreamClient.connect(host, streamPort, token)
                if (connected) {
                    withContext(Dispatchers.Main) {
                        phoneCameraStreamer.startStreaming(lifecycleOwner)
                    }
                    _cameraError.value = null
                    onOutcome?.invoke(true, "Virtual Camera Live")
                } else {
                    sendCommand("camera_stop")
                    fail("Failed to connect to video stream port $host:$streamPort")
                }
            }
        }
    }

    fun stopCamera(onResult: ((CommandResultPayload) -> Unit)? = null) {
        scope.launch(Dispatchers.Main) {
            phoneCameraStreamer.stopStreaming()
        }
        cameraStreamClient.disconnect()
        _cameraError.value = null
        sendCommand("camera_stop", null, onResult)
    }

    fun toggleCamera(lifecycleOwner: LifecycleOwner, onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (phoneCameraStreamer.isStreamingFlow.value) {
            stopCamera { res -> onOutcome?.invoke(res.success, res.message) }
        } else {
            startCamera(lifecycleOwner, onOutcome)
        }
    }

    fun toggleCameraTorch() {
        val next = !phoneCameraStreamer.isTorchEnabledFlow.value
        phoneCameraStreamer.toggleTorch(next)
        val params = buildJsonObject { put("torch", next) }
        sendCommand("camera_set_control", params)
    }

    fun switchCameraLens(lifecycleOwner: LifecycleOwner) {
        phoneCameraStreamer.switchLens(lifecycleOwner)
        val isBack = phoneCameraStreamer.lensFacingFlow.value == androidx.camera.core.CameraSelector.LENS_FACING_BACK
        val lensName = if (isBack) "back" else "front"
        val params = buildJsonObject { put("lens", lensName) }
        sendCommand("camera_set_control", params)
    }

    fun setCameraZoom(zoomRatio: Float) {
        phoneCameraStreamer.setZoomRatio(zoomRatio)
        val params = buildJsonObject { put("zoom_ratio", zoomRatio.toDouble()) }
        sendCommand("camera_set_control", params)
    }

    fun disconnect() {
        isUserInitiatedDisconnect = true
        isPairingSession = false
        pendingPairingToken = null
        failPendingCallbacks("User disconnected")
        reconnectJob?.cancel()
        reconnectJob = null

        val socket = activeWebSocket
        if (phoneMicStreamer.isLive() && _status.value == ConnectionStatus.CONNECTED) {
            sendCommand("discord_mic_stop")
        }
        phoneMicStreamer.stopStreaming()

        if (phoneCameraStreamer.isStreamingFlow.value) {
            scope.launch(Dispatchers.Main) {
                phoneCameraStreamer.stopStreaming()
            }
            cameraStreamClient.disconnect()
            if (_status.value == ConnectionStatus.CONNECTED) {
                sendCommand("camera_stop")
            }
        }

        try {
            socket?.close(1000, "User disconnected")
        } catch (_: Exception) {
        }
        handleDisconnect(socket)
        _connectedHost.value = null
        _audioRoutingState.value = AudioRoutingStateData()
        _cameraState.value = CameraStateData()
    }
}

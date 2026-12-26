package dev.desx.connection

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import dev.desx.audio.HeadsetMonitor
import dev.desx.audio.MicSourceMode
import dev.desx.audio.PcAudioPlayer
import dev.desx.audio.PhoneHeadsetState
import dev.desx.audio.PhoneMicStreamer
import dev.desx.audio.PhonePlaybackStreamer
import dev.desx.camera.CameraStreamClient
import dev.desx.camera.PhoneCameraStreamer
import dev.desx.model.*
import dev.desx.pairing.PairedDeck
import dev.desx.pairing.PairingManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.*
import okio.ByteString.Companion.toByteString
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

    private val clientKeyManager = ClientKeyManager(
        deviceIdProvider = { pairingManager.clientDeviceId }
    )
    private val pinnedTrustManager = TlsPinningTrustManager {
        val snap = tlsDeckState.get()
        snap.deck?.certFingerprintSha256 ?: snap.pendingFingerprint
    }
    private val sslContext = TlsPinningTrustManager.createSslContext(
        trustManager = pinnedTrustManager,
        keyManager = clientKeyManager.createKeyManager()
    )

    private val client = OkHttpClient.Builder()
        .sslSocketFactory(sslContext.socketFactory, pinnedTrustManager)
        .hostnameVerifier(TlsPinningTrustManager.AllowAllHostnameVerifier)
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private var activeWebSocket: WebSocket? = null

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

    private val _audioBridgeState = MutableStateFlow(AudioBridgeStateData())
    val audioBridgeState: StateFlow<AudioBridgeStateData> = _audioBridgeState.asStateFlow()

    private val _isProjectionActive = MutableStateFlow(false)
    val isProjectionActive: StateFlow<Boolean> = _isProjectionActive.asStateFlow()

    private val headsetMonitor = HeadsetMonitor(context) { state ->
        sendPhoneHeadsetState(state)
    }

    private val pcAudioPlayer = PcAudioPlayer(context) {
        scope.launch {
            sendCommand("audio_bridge_stop")
        }
    }

    private val phonePlaybackStreamer = PhonePlaybackStreamer(
        context = context,
        scope = scope,
        onSendFrame = { bytes, offset, length -> sendAudioChunk(bytes, offset, length) },
        onProjectionStateChanged = { ready ->
            _isProjectionActive.value = ready
            sendPhoneHeadsetState(headsetMonitor.state.value)
        },
        onStopped = {
            if (_audioBridgeState.value.activeDirection == "phone_to_pc") {
                sendCommand("audio_bridge_stop")
            }
        }
    )

    private val _adbWirelessState = MutableStateFlow(AdbWirelessStateData())
    val adbWirelessState: StateFlow<AdbWirelessStateData> = _adbWirelessState.asStateFlow()

    private val _screenShareState = MutableStateFlow(ScreenShareStateData())
    val screenShareState: StateFlow<ScreenShareStateData> = _screenShareState.asStateFlow()

    private val _micError = MutableStateFlow<String?>(null)
    val micError: StateFlow<String?> = _micError.asStateFlow()

    private val recordingChunkSync = RecordingChunkSync(
        context = context,
        scope = scope,
        sendCommand = { action, params -> sendCommand(action, params) },
        onSyncedCountAdvanced = { newCount ->
            if (newCount > _syncedChunksCount.value) {
                _syncedChunksCount.value = newCount
            }
        },
        onStitchResult = { message -> _lastSavedRecording.value = message }
    )

    private val messageRouter = ConnectionMessageRouter(
        context = context,
        json = json,
        recordingChunkSync = recordingChunkSync,
        callbacks = object : ConnectionMessageRouter.Callbacks {
            override fun onPairResponse(webSocket: WebSocket, resp: PairResponsePayload?) {
                if (resp != null && resp.status == "approved") {
                    Log.i(TAG, "mTLS pairing approved, client cert pinned (fp=${resp.certFingerprintSha256})")
                    isPairingSession = false
                    pendingPairingToken = null
                    val updatedState = tlsDeckState.updateAndGet { snap ->
                        val active = snap.deck
                        if (active != null) {
                            val updatedDeck = active.copy(
                                certFingerprintSha256 = active.certFingerprintSha256 ?: snap.pendingFingerprint,
                                clientCertFingerprintSha256 = resp.certFingerprintSha256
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

            override fun onWelcome(welcome: WelcomePayload) {
                _status.value = ConnectionStatus.CONNECTED
                _connectedHost.value = welcome.hostname
                _capabilities.value = welcome.capabilities
                reconnectJob?.cancel()
                reconnectJob = null
                reconnectAttempt = 0
                Log.i(TAG, "Authenticated with ${welcome.hostname}, capabilities: ${welcome.capabilities}")
                headsetMonitor.start()
                sendPhoneHeadsetState(headsetMonitor.state.value)
            }

            override fun onAuthError(webSocket: WebSocket, err: AuthErrorPayload?) {
                Log.e(TAG, "Authentication failed: ${err?.code} - ${err?.message}")
                _lastErrorMessage.value = err?.message ?: "Authentication failed: ${err?.code}"
                _status.value = ConnectionStatus.AUTH_FAILED
                isPairingSession = false
                pendingPairingToken = null
                failPendingCallbacks("Authentication failed: ${err?.message}")
                webSocket.close(1000, "Auth failed")
            }

            override fun onCommandResult(id: String, result: CommandResultPayload) {
                val pending = pendingCommandCallbacks.remove(id)
                pending?.timeoutJob?.cancel()
                pending?.callback?.invoke(result)
            }

            override fun onMetrics(metrics: SystemMetricsData) {
                _liveMetrics.value = metrics
            }

            override fun onObsState(obs: ObsStateData) {
                _obsState.value = obs
            }

            override fun onDiscordState(discord: DiscordVcStateData) {
                if (_discordState.value?.isRecording != true && discord.isRecording) {
                    _syncedChunksCount.value = 0
                    _lastSavedRecording.value = null
                }
                reconcileDiscordState(discord)
                _discordState.value = discord
            }

            override fun onAudioRoutingState(routing: AudioRoutingStateData) {
                _audioRoutingState.value = routing
            }

            override fun onAudioBridgeState(bridge: AudioBridgeStateData) {
                _audioBridgeState.value = bridge
                reconcileAudioBridge(bridge)
            }

            override fun onCameraState(cam: CameraStateData) {
                _cameraState.value = cam
            }

            override fun onClipboardUpdate(clip: ClipboardUpdateEventData) {
                onClipboardUpdateListener?.invoke(clip)
            }

            override fun onClipboardImageOffer(offer: ClipboardImageOfferData) {
                onClipboardImageOfferListener?.invoke(offer)
            }

            override fun onClipboardImageAbort(abort: ClipboardImageAbortData) {
                onClipboardImageAbortListener?.invoke(abort)
            }

            override fun onClipboardImageAck(ack: ClipboardImageAckData) {
                onClipboardImageAckListener?.invoke(ack)
            }

            override fun onAdbWirelessState(state: AdbWirelessStateData) {
                _adbWirelessState.value = state
            }

            override fun onAdbWirelessSetEnabled(enabled: Boolean) {
                onAdbWirelessSetEnabledListener?.invoke(enabled)
            }

            override fun onScreenShareState(state: ScreenShareStateData) {
                _screenShareState.value = state
            }

            override fun onMicSetEnabled(enabled: Boolean) {
                onMicSetEnabledListener?.invoke(enabled)
            }

            override fun onCameraSetEnabled(enabled: Boolean) {
                onCameraSetEnabledListener?.invoke(enabled)
            }
        }
    )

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
        onError = { msg -> _cameraError.value = msg }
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

        internal fun isValidRecordingSessionId(sessionId: String): Boolean {
            return RecordingChunkSync.isValidRecordingSessionId(sessionId)
        }

        internal fun sha256Hex(bytes: ByteArray): String {
            return RecordingChunkSync.sha256Hex(bytes)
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
            Request.Builder().url(wsUrl).build()
        } catch (e: IllegalArgumentException) {
            val msg = "Malformed WebSocket URL '$wsUrl': ${e.message}"
            Log.w(TAG, msg, e)
            _lastErrorMessage.value = msg
            handleDisconnect(null)
            return
        }

        val oldSocket = activeWebSocket
        activeWebSocket = null
        runCatching { oldSocket?.cancel() }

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
                    val hello = WireMessage(
                        type = "hello",
                        id = UUID.randomUUID().toString(),
                        payload = json.encodeToJsonElement(
                            HelloPayload(
                                protocolVersion = CURRENT_PROTOCOL_VERSION,
                                deviceId = pairingManager.clientDeviceId,
                                clientName = "${Build.MANUFACTURER} ${Build.MODEL}"
                            )
                        )
                    )
                    webSocket.send(json.encodeToString(hello))
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (webSocket !== activeWebSocket) return
                messageRouter.route(webSocket, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                if (webSocket !== activeWebSocket) return
                if (bytes.size > 0 && bytes[0] == dev.desx.clipboard.ClipboardImageTransfer.FRAME_CLIPBOARD_IMAGE) {
                    onClipboardImageChunkListener?.invoke(bytes.toByteArray())
                } else if (bytes.size > 2 && bytes[0] == PcAudioPlayer.FRAME_PC_TO_PHONE) {
                    pcAudioPlayer.enqueueWireFrame(bytes.toByteArray())
                }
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

    /**
     * Defensive mirror of the daemon's Discord reconciliation.
     */
    private fun reconcileDiscordState(state: DiscordVcStateData) {
        val now = SystemClock.elapsedRealtime()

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

    private fun failPendingCallbacks(reason: String) {
        val callbacks = pendingCommandCallbacks.toMap()
        pendingCommandCallbacks.clear()
        callbacks.forEach { (_, pending) ->
            pending.timeoutJob.cancel()
            try {
                pending.callback.invoke(CommandResultPayload(false, pending.action, reason))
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
        onDisconnectCleanupListener?.invoke()
        _liveMetrics.value = null
        _obsState.value = null
        _discordState.value = null
        phoneMicStreamer.stopStreaming()
        pcAudioPlayer.stop()
        headsetMonitor.stop()
        scope.launch {
            phonePlaybackStreamer.stop()
        }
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
            payload = json.encodeToJsonElement(CommandPayload(action = action, params = params))
        )
        ws.send(json.encodeToString(cmd))
    }

    fun killProcess(pid: Long, force: Boolean = false, onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("process_kill", buildJsonObject { put("pid", pid); put("force", force) }, onResult)

    fun setObsScene(scene: String, onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("obs_set_scene", buildJsonObject { put("scene", scene) }, onResult)

    fun toggleObsRecord(onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("obs_toggle_record", null, onResult)

    fun toggleObsVirtualCam(onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("obs_toggle_virtual_cam", null, onResult)

    fun toggleObsWindow(onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("obs_toggle_window", null, onResult)

    fun toggleObsSource(scene: String, itemId: Long, enabled: Boolean, onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand(
            "obs_toggle_source",
            buildJsonObject { put("scene", scene); put("item_id", itemId); put("enabled", enabled) },
            onResult
        )

    fun sendNotificationPost(payload: NotificationPostPayload) {
        if (_status.value != ConnectionStatus.CONNECTED) return
        sendCommand("notification_post", json.encodeToJsonElement(payload).jsonObject)
    }

    fun sendNotificationRemove(payload: NotificationRemovePayload) {
        if (_status.value != ConnectionStatus.CONNECTED) return
        sendCommand("notification_remove", json.encodeToJsonElement(payload).jsonObject)
    }

    var onClipboardUpdateListener: ((ClipboardUpdateEventData) -> Unit)? = null
    var onClipboardImageOfferListener: ((ClipboardImageOfferData) -> Unit)? = null
    var onClipboardImageAbortListener: ((ClipboardImageAbortData) -> Unit)? = null
    var onClipboardImageAckListener: ((ClipboardImageAckData) -> Unit)? = null
    var onClipboardImageChunkListener: ((ByteArray) -> Unit)? = null
    var onDisconnectCleanupListener: (() -> Unit)? = null
    var onAdbWirelessSetEnabledListener: ((Boolean) -> Unit)? = null
    var onMicSetEnabledListener: ((Boolean) -> Unit)? = null
    var onCameraSetEnabledListener: ((Boolean) -> Unit)? = null

    fun sendAdbWirelessConnect(onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        sendCommand("adb_wireless_connect", buildJsonObject {}) { onOutcome?.invoke(it.success, it.message) }
    }

    fun sendAdbWirelessDisconnect(onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        sendCommand("adb_wireless_disconnect", buildJsonObject {}) { onOutcome?.invoke(it.success, it.message) }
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
        val payload = AdbWirelessReportPayload(enabled = enabled, permissionGranted = permissionGranted, error = error)
        sendCommand("adb_wireless_report", json.encodeToJsonElement(payload).jsonObject)
    }

    fun sendAdbWirelessPair(pairingCode: String, onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        val payload = AdbWirelessPairPayload(pairingCode = pairingCode.trim())
        sendCommand("adb_wireless_pair", json.encodeToJsonElement(payload).jsonObject) {
            onOutcome?.invoke(it.success, it.message)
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
        sendCommand("screen_share_start", json.encodeToJsonElement(params).jsonObject) {
            onOutcome?.invoke(it.success, it.message)
        }
    }

    fun stopScreenShare(onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        sendCommand("screen_share_stop", buildJsonObject {}) { onOutcome?.invoke(it.success, it.message) }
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
        sendCommand("clipboard_set", params) { onOutcome?.invoke(it.success, it.message) }
    }

    fun sendClipboardImageOffer(offer: ClipboardImageOfferData, onOutcome: ((Boolean, String) -> Unit)? = null) {
        if (_status.value != ConnectionStatus.CONNECTED) {
            onOutcome?.invoke(false, "Not connected to desktop")
            return
        }
        sendCommand("clipboard_image_offer", json.encodeToJsonElement(offer).jsonObject) {
            onOutcome?.invoke(it.success, it.message)
        }
    }

    fun sendClipboardImageAbort(transferId: String, reason: String) {
        if (_status.value != ConnectionStatus.CONNECTED) return
        val params = json.encodeToJsonElement(ClipboardImageAbortData(transferId, reason)).jsonObject
        sendCommand("clipboard_image_abort", params)
    }

    fun sendClipboardImageAck(transferId: String, success: Boolean, reason: String?) {
        if (_status.value != ConnectionStatus.CONNECTED) return
        val params = json.encodeToJsonElement(ClipboardImageAckData(transferId, success, reason)).jsonObject
        sendCommand("clipboard_image_ack", params)
    }

    fun sendClipboardBinaryChunk(frame: ByteArray): Boolean {
        val ws = activeWebSocket ?: return false
        return ws.send(frame.toByteString(0, frame.size))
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
            val parsed = result.data?.let {
                runCatching { json.decodeFromJsonElement<ClipboardGetResult>(it) }.getOrNull()
            }
            if (parsed?.kind == "image" && parsed.transferId != null && parsed.mime != null && parsed.sha256 != null) {
                onClipboardImageOfferListener?.invoke(
                    ClipboardImageOfferData(
                        transferId = parsed.transferId,
                        mime = parsed.mime,
                        sizeBytes = parsed.sizeBytes,
                        sha256 = parsed.sha256,
                        chunkSize = parsed.chunkSize,
                        totalChunks = parsed.totalChunks,
                        timestamp = parsed.timestamp,
                        source = "desktop"
                    )
                )
                onOutcome.invoke(true, "Receiving image…")
                return@sendCommand
            }
            val text = parsed?.text ?: result.message
            onOutcome.invoke(true, text)
        }
    }

    fun sendAudioChunk(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
        val ws = activeWebSocket ?: return
        ws.send(bytes.toByteString(offset, length))
    }

    fun toggleDiscordRecord(onResult: ((CommandResultPayload) -> Unit)? = null) {
        if (_discordState.value?.isRecording != true) {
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

    fun toggleAutoAudioRouting(enabled: Boolean? = null, onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("audio_auto_route_toggle", enabled?.let { buildJsonObject { put("enabled", it) } }, onResult)

    fun routeToBluetoothNow(onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("audio_route_bluetooth_now", null, onResult)

    fun routeToAudioDeviceNow(onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("audio_route_bluetooth_now", null, onResult)

    fun refreshAudioRoutingState(onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("audio_auto_route_get_state", null, onResult)

    private fun sendPhoneHeadsetState(state: PhoneHeadsetState) {
        if (_status.value != ConnectionStatus.CONNECTED) return
        val params = buildJsonObject {
            put("connected", state.connected)
            put("device_type", state.deviceType)
            state.deviceName?.let { put("device_name", it) }
            put("projection_ready", phonePlaybackStreamer.isProjectionReady())
        }
        sendCommand("phone_audio_device_state", params)
    }

    private fun reconcileAudioBridge(bridge: AudioBridgeStateData) {
        when (bridge.activeDirection) {
            "pc_to_phone" -> {
                scope.launch { phonePlaybackStreamer.stop() }
                pcAudioPlayer.start()
            }
            "phone_to_pc" -> {
                pcAudioPlayer.stop()
                if (phonePlaybackStreamer.isProjectionReady()) {
                    scope.launch {
                        phonePlaybackStreamer.start(bridge.bitrateKbps)
                    }
                }
            }
            else -> {
                pcAudioPlayer.stop()
                scope.launch { phonePlaybackStreamer.stop() }
            }
        }
    }

    fun startAudioBridge(
        direction: String,
        mutePcSpeakers: Boolean? = null,
        onResult: ((CommandResultPayload) -> Unit)? = null
    ) {
        val params = buildJsonObject {
            put("direction", direction)
            mutePcSpeakers?.let { put("mute_pc_speakers", it) }
        }
        sendCommand("audio_bridge_start", params, onResult)
    }

    fun stopAudioBridge(onResult: ((CommandResultPayload) -> Unit)? = null) =
        sendCommand("audio_bridge_stop", null, onResult)

    fun setAudioBridgeMode(
        autoEnabled: Boolean,
        mutePcSpeakers: Boolean? = null,
        bitrateKbps: Int? = null,
        onResult: ((CommandResultPayload) -> Unit)? = null
    ) {
        val params = buildJsonObject {
            put("auto_enabled", autoEnabled)
            mutePcSpeakers?.let { put("mute_pc_speakers", it) }
            bitrateKbps?.let { put("bitrate_kbps", it) }
        }
        sendCommand("audio_bridge_set_mode", params, onResult)
    }

    fun attachMediaProjection(resultCode: Int, data: Intent): Boolean {
        val ok = phonePlaybackStreamer.attachProjection(resultCode, data)
        if (ok && _audioBridgeState.value.status == "awaiting_projection") {
            startAudioBridge("phone_to_pc")
        }
        return ok
    }

    fun releaseMediaProjection() {
        scope.launch {
            phonePlaybackStreamer.stop()
            phonePlaybackStreamer.releaseProjection()
        }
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
                val token = runCatching {
                    json.decodeFromString<CameraStartResult>(result.message).sessionToken
                }.getOrElse {
                    result.message.substringAfter("session_token\":\"").substringBefore("\"")
                }

                val streamPort = runCatching {
                    json.decodeFromString<CameraStartResult>(result.message).streamPort
                }.getOrDefault(8766)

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
        phoneCameraStreamer.stopStreaming()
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
        sendCommand("camera_set_control", buildJsonObject { put("torch", next) })
    }

    fun switchCameraLens(lifecycleOwner: LifecycleOwner) {
        phoneCameraStreamer.switchLens(lifecycleOwner)
        val isBack = phoneCameraStreamer.lensFacingFlow.value == androidx.camera.core.CameraSelector.LENS_FACING_BACK
        sendCommand("camera_set_control", buildJsonObject { put("lens", if (isBack) "back" else "front") })
    }

    fun setCameraZoom(zoomRatio: Float) {
        phoneCameraStreamer.setZoomRatio(zoomRatio)
        sendCommand("camera_set_control", buildJsonObject { put("zoom_ratio", zoomRatio.toDouble()) })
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
            phoneCameraStreamer.stopStreaming()
            cameraStreamClient.disconnect()
            if (_status.value == ConnectionStatus.CONNECTED) {
                sendCommand("camera_stop")
            }
        }

        runCatching { socket?.close(1000, "User disconnected") }
        handleDisconnect(socket)
        _connectedHost.value = null
        _audioRoutingState.value = AudioRoutingStateData()
        _audioBridgeState.value = AudioBridgeStateData()
        _cameraState.value = CameraStateData()
        phonePlaybackStreamer.releaseProjection()
    }
}

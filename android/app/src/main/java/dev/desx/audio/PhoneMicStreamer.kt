package dev.desx.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class MicSourceMode(val displayName: String, val audioSource: Int) {
    CAMCORDER("Far-Field (Desk/Room)", MediaRecorder.AudioSource.CAMCORDER),
    VOICE_RECOGNITION("Voice Recognition", MediaRecorder.AudioSource.VOICE_RECOGNITION),
    MIC("Close-Talk (Handset)", MediaRecorder.AudioSource.MIC)
}

class PhoneMicStreamer(
    private val context: Context,
    private val onAudioChunk: (ByteArray, Int, Int) -> Unit,
    private val onCaptureStalled: (String) -> Unit = {}
) {
    constructor(context: Context, legacyOnAudioChunk: (ByteArray) -> Unit) : this(
        context,
        { bytes, offset, length -> legacyOnAudioChunk(bytes.copyOfRange(offset, offset + length)) }
    )

    // Pre-allocated PCM fallback buffer owned strictly by the capture IO coroutine.
    private val pcmPacketBuffer = ByteArray(1 + CHUNK_SIZE_BYTES).apply { this[0] = 0x00 }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var gainControl: AutomaticGainControl? = null
    private var opusEncoder: OpusEncoderWrapper? = null

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lifecycleMutex = Mutex()
    private val isStreaming = AtomicBoolean(false)
    private val desiredGeneration = AtomicLong(0)

    // Guarded by lifecycleMutex.
    private var activeSessionGeneration: Long = 0L

    @Volatile
    private var streamingJob: Job? = null

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _isStreamingFlow = MutableStateFlow(false)
    val isStreamingFlow: StateFlow<Boolean> = _isStreamingFlow.asStateFlow()

    private val _currentSourceMode = MutableStateFlow(MicSourceMode.MIC)
    val currentSourceMode: StateFlow<MicSourceMode> = _currentSourceMode.asStateFlow()

    private val _gainFactor = MutableStateFlow(1.5f)
    val gainFactor: StateFlow<Float> = _gainFactor.asStateFlow()

    private val _isNoiseSuppressionEnabled = MutableStateFlow(true)
    val isNoiseSuppressionEnabled: StateFlow<Boolean> = _isNoiseSuppressionEnabled.asStateFlow()

    private val _isEchoCancellationEnabled = MutableStateFlow(true)
    val isEchoCancellationEnabled: StateFlow<Boolean> = _isEchoCancellationEnabled.asStateFlow()

    private val _isNoiseGateEnabled = MutableStateFlow(true)
    val isNoiseGateEnabled: StateFlow<Boolean> = _isNoiseGateEnabled.asStateFlow()

    fun setGainFactor(gain: Float) {
        val clamped = gain.coerceIn(0.5f, 3.0f)
        _gainFactor.value = clamped
        Log.d(TAG, "Mic gain updated to ${String.format(java.util.Locale.US, "%.2f", clamped)}x")
    }

    /**
     * Updates the preferred audio source mode without restarting capture directly.
     * Callers owning session state (e.g. `DeckConnectionManager`) must invoke
     * [restartForSourceMode] under their generation guard when live.
     */
    fun setSourceMode(mode: MicSourceMode): Boolean {
        if (_currentSourceMode.value == mode) return false
        _currentSourceMode.value = mode
        Log.i(TAG, "Selected mic source mode ${mode.displayName} (${mode.audioSource})")
        return true
    }

    fun setNoiseSuppression(enabled: Boolean) {
        _isNoiseSuppressionEnabled.value = enabled
        try {
            noiseSuppressor?.enabled = enabled
            Log.i(TAG, "NoiseSuppressor enabled set to $enabled")
        } catch (e: Exception) {
            Log.w(TAG, "Error setting NoiseSuppressor enabled state", e)
        }
    }

    fun setEchoCancellation(enabled: Boolean) {
        _isEchoCancellationEnabled.value = enabled
        try {
            echoCanceler?.enabled = enabled
            Log.i(TAG, "AcousticEchoCanceler enabled set to $enabled")
        } catch (e: Exception) {
            Log.w(TAG, "Error setting AcousticEchoCanceler enabled state", e)
        }
    }

    fun setNoiseGate(enabled: Boolean) {
        _isNoiseGateEnabled.value = enabled
        Log.i(TAG, "Software NoiseGate enabled set to $enabled")
    }

    companion object {
        private const val TAG = "PhoneMicStreamer"
        const val SAMPLE_RATE = 48000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        // 960 samples @ 48kHz = 20ms of audio, 16-bit mono = 1920 bytes
        const val CHUNK_SAMPLES = 960
        const val CHUNK_SIZE_BYTES = CHUNK_SAMPLES * 2

        private const val ZERO_READ_BACKOFF_MS = 10L
        private const val MAX_CONSECUTIVE_ZERO_READS = 100
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(preferredSource: Int, bufferSize: Int): AudioRecord? {
        val candidates = mutableListOf<Int>()
        candidates.add(preferredSource)
        if (!candidates.contains(MediaRecorder.AudioSource.CAMCORDER)) {
            candidates.add(MediaRecorder.AudioSource.CAMCORDER)
        }
        if (!candidates.contains(MediaRecorder.AudioSource.VOICE_RECOGNITION)) {
            candidates.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        }
        if (!candidates.contains(MediaRecorder.AudioSource.MIC)) {
            candidates.add(MediaRecorder.AudioSource.MIC)
        }

        for (source in candidates) {
            try {
                val record = AudioRecord(
                    source,
                    SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    bufferSize
                )
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    Log.i(TAG, "AudioRecord initialized successfully with audioSource=$source")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && audioManager != null) {
                        try {
                            val inputDevices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                            for (dev in inputDevices) {
                                if (dev.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                                    Log.d(
                                        TAG,
                                        "Available input builtin mic: id=${dev.id}, name=${dev.productName}"
                                    )
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Error inspecting audio devices", e)
                        }
                    }
                    return record
                } else {
                    Log.w(TAG, "AudioRecord failed to initialize with audioSource=$source, releasing")
                    record.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Exception creating AudioRecord for audioSource=$source", e)
            }
        }
        return null
    }

    suspend fun startStreaming(shouldContinue: () -> Boolean = { true }): Boolean {
        val myGeneration = desiredGeneration.incrementAndGet()
        return lifecycleMutex.withLock {
            if (isStreaming.get() && activeSessionGeneration == myGeneration) return@withLock true
            if (desiredGeneration.get() != myGeneration || !shouldContinue()) {
                return@withLock false
            }
            startLocked(myGeneration, shouldContinue)
        }
    }

    suspend fun restartForSourceMode(shouldContinue: () -> Boolean = { true }): Boolean {
        val myGeneration = desiredGeneration.incrementAndGet()
        return lifecycleMutex.withLock {
            stopAndReleaseLocked()
            if (desiredGeneration.get() != myGeneration || !shouldContinue()) {
                return@withLock false
            }
            startLocked(myGeneration, shouldContinue)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun startLocked(
        myGeneration: Long,
        shouldContinue: () -> Boolean
    ): Boolean {
        stopAndReleaseLocked()
        if (desiredGeneration.get() != myGeneration || !shouldContinue()) {
            return false
        }

        try {
            val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            val bufferSize = minBufferSize.coerceAtLeast(CHUNK_SIZE_BYTES * 4)

            val record = createAudioRecord(_currentSourceMode.value.audioSource, bufferSize)
            if (record == null) {
                Log.e(TAG, "Failed to initialize any AudioRecord source candidate")
                return false
            }
            audioRecord = record

            val sessionId = record.audioSessionId

            if (NoiseSuppressor.isAvailable()) {
                try {
                    noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply {
                        enabled = _isNoiseSuppressionEnabled.value
                    }
                    Log.i(TAG, "Hardware NoiseSuppressor enabled=${_isNoiseSuppressionEnabled.value}")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not enable NoiseSuppressor", e)
                }
            }

            if (AcousticEchoCanceler.isAvailable()) {
                try {
                    echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply {
                        enabled = _isEchoCancellationEnabled.value
                    }
                    Log.i(TAG, "Hardware AcousticEchoCanceler enabled=${_isEchoCancellationEnabled.value}")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not enable AcousticEchoCanceler", e)
                }
            }

            if (AutomaticGainControl.isAvailable()) {
                try {
                    gainControl = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
                    Log.i(TAG, "Hardware AutomaticGainControl enabled")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not enable AutomaticGainControl", e)
                }
            }

            // Initialize async MediaCodec Opus encoder (48kHz mono @ 48 kbps).
            val encoder = OpusEncoderWrapper(SAMPLE_RATE, 1, 48000) { bytes, offset, length ->
                if (isStreaming.get() && desiredGeneration.get() == myGeneration) {
                    onAudioChunk(bytes, offset, length)
                }
            }
            opusEncoder = encoder

            if (desiredGeneration.get() != myGeneration || !shouldContinue()) {
                stopAndReleaseLocked()
                return false
            }

            record.startRecording()
            activeSessionGeneration = myGeneration
            isStreaming.set(true)
            _isStreamingFlow.value = true

            streamingJob = scope.launch {
                val shortBuffer = ShortArray(CHUNK_SAMPLES)
                var chunkCounter = 0
                var captureStalled: String? = null

                capture@ while (isActive && isStreaming.get() && desiredGeneration.get() == myGeneration) {
                    var offset = 0
                    var zeroReads = 0
                    while (
                        offset < shortBuffer.size &&
                        isActive &&
                        isStreaming.get() &&
                        desiredGeneration.get() == myGeneration
                    ) {
                        val samplesRead = record.read(shortBuffer, offset, shortBuffer.size - offset)
                        when {
                            samplesRead > 0 -> {
                                offset += samplesRead
                                zeroReads = 0
                            }
                            samplesRead < 0 -> {
                                captureStalled = "AudioRecord read error ($samplesRead)"
                                break@capture
                            }
                            else -> {
                                zeroReads++
                                if (zeroReads >= MAX_CONSECUTIVE_ZERO_READS) {
                                    captureStalled =
                                        "Microphone delivered no audio for ${ZERO_READ_BACKOFF_MS * MAX_CONSECUTIVE_ZERO_READS} ms"
                                    break@capture
                                }
                                delay(ZERO_READ_BACKOFF_MS)
                            }
                        }
                    }

                    if (
                        offset == shortBuffer.size &&
                        isActive &&
                        isStreaming.get() &&
                        desiredGeneration.get() == myGeneration
                    ) {
                        chunkCounter++
                        val currentGain = _gainFactor.value
                        val gateEnabled = _isNoiseGateEnabled.value

                        var rawSumSquares = 0.0
                        for (i in 0 until shortBuffer.size) {
                            val rawSample = shortBuffer[i]
                            rawSumSquares += rawSample.toLong() * rawSample.toLong()
                        }
                        val rawRms = Math.sqrt(rawSumSquares / shortBuffer.size)

                        val gateFactor = if (gateEnabled && rawRms < 35.0) {
                            val ratio = (rawRms / 35.0)
                            ratio * ratio
                        } else {
                            1.0
                        }

                        var sumSquares = 0.0
                        for (i in 0 until shortBuffer.size) {
                            val sample = shortBuffer[i]
                            val gated = (sample * gateFactor).toFloat()
                            val amplified = gated * currentGain
                            val processed = when {
                                amplified > 28000f -> 28000.0 + 4767.0 * Math.tanh((amplified - 28000.0) / 4767.0)
                                amplified < -28000f -> -28000.0 - 4768.0 * Math.tanh((-28000.0 - amplified) / 4768.0)
                                else -> amplified.toDouble()
                            }.toInt().coerceIn(-32768, 32767).toShort()
                            shortBuffer[i] = processed
                            sumSquares += processed.toLong() * processed.toLong()
                        }
                        val rms = Math.sqrt(sumSquares / shortBuffer.size)
                        if (chunkCounter % 2 == 0) {
                            _micLevel.value = (rms / 2500.0).toFloat().coerceIn(0f, 1f)
                        }
                        if (chunkCounter % 50 == 0) {
                            val codecState = if (encoder.isAvailable()) {
                                "Opus (async)"
                            } else {
                                "PCM (fallback)"
                            }
                            Log.d(
                                TAG,
                                "Mic captured: chunk=$chunkCounter, RMS=${String.format("%.1f", rms)} (raw=${String.format("%.1f", rawRms)}), gain=${String.format(java.util.Locale.US, "%.2f", currentGain)}x, NS=${_isNoiseSuppressionEnabled.value}, AEC=${_isEchoCancellationEnabled.value}, gate=$gateEnabled, codec=$codecState"
                            )
                        }

                        if (!encoder.submitFrame(shortBuffer)) {
                            // Encoder unavailable or failed: emit raw 16-bit PCM (wire prefix 0x00).
                            var outOffset = 1
                            for (i in 0 until shortBuffer.size) {
                                val sample = shortBuffer[i].toInt()
                                pcmPacketBuffer[outOffset++] = (sample and 0xFF).toByte()
                                pcmPacketBuffer[outOffset++] = ((sample shr 8) and 0xFF).toByte()
                            }
                            onAudioChunk(pcmPacketBuffer, 0, 1 + CHUNK_SIZE_BYTES)
                        }
                    }
                }

                val stallReason = captureStalled
                if (stallReason != null && desiredGeneration.get() == myGeneration && isStreaming.get()) {
                    Log.w(TAG, "Capture stalled: $stallReason")
                    isStreaming.set(false)
                    _isStreamingFlow.value = false
                    _micLevel.value = 0f
                    // Never acquire lifecycleMutex here; onCaptureStalled triggers serialized stopStreaming().
                    onCaptureStalled(stallReason)
                }
            }

            Log.i(TAG, "Started clean microphone streaming (48kHz mono, async Opus/PCM adaptive)")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio recording", e)
            stopAndReleaseLocked()
            return false
        }
    }

    /**
     * Non-blocking stop request safe from UI/service/disconnect paths.
     *
     * Immediately flips streaming flags and invalidates the current generation,
     * then serializes `AudioRecord.stop()`, `streamingJob.join()`, and native
     * resource release under [lifecycleMutex]. A queued stop never cancels a
     * newer session started after it.
     */
    fun stopStreaming() {
        val stopGeneration = desiredGeneration.incrementAndGet()
        isStreaming.set(false)
        _isStreamingFlow.value = false
        _micLevel.value = 0f
        streamingJob?.cancel()

        scope.launch {
            lifecycleMutex.withLock {
                if (activeSessionGeneration <= stopGeneration) {
                    stopAndReleaseLocked()
                }
            }
        }
    }

    private suspend fun stopAndReleaseLocked() {
        isStreaming.set(false)
        _isStreamingFlow.value = false
        _micLevel.value = 0f

        val job = streamingJob
        streamingJob = null
        job?.cancel()

        // Unblock any pending blocking AudioRecord.read() before joining,
        // and only release native handles strictly after the IO coroutine exits.
        try {
            audioRecord?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioRecord", e)
        }

        job?.join()
        releaseResourcesLocked()
        activeSessionGeneration = 0L
        Log.i(TAG, "Stopped microphone streaming and released DSP effects")
    }

    private fun releaseResourcesLocked() {
        try {
            opusEncoder?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing Opus encoder", e)
        }
        opusEncoder = null

        try {
            noiseSuppressor?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing NoiseSuppressor", e)
        }
        noiseSuppressor = null

        try {
            echoCanceler?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing AcousticEchoCanceler", e)
        }
        echoCanceler = null

        try {
            gainControl?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing audio effects", e)
        }
        gainControl = null

        try {
            audioRecord?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing AudioRecord", e)
        }
        audioRecord = null
    }

    fun isLive(): Boolean = isStreaming.get()
}

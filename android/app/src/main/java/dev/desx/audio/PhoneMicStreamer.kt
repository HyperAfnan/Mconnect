package dev.desx.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    // Pre-allocated packet buffers to eliminate 50 Hz GC allocations
    private val opusPacketBuffer = ByteArray(1 + 2048).apply { this[0] = 0x01 }
    private val pcmPacketBuffer = ByteArray(1 + CHUNK_SIZE_BYTES).apply { this[0] = 0x00 }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var gainControl: AutomaticGainControl? = null
    private var opusEncoder: OpusEncoderWrapper? = null
    private var streamingJob: Job? = null
    private val isStreaming = AtomicBoolean(false)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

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

    fun setSourceMode(mode: MicSourceMode) {
        if (_currentSourceMode.value == mode) return
        _currentSourceMode.value = mode
        Log.i(TAG, "Switched mic source mode to ${mode.displayName} (${mode.audioSource})")
        if (isStreaming.get()) {
            stopStreaming()
            startStreaming()
        }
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
                                    Log.d(TAG, "Available input builtin mic: id=${dev.id}, name=${dev.productName}")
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

    @SuppressLint("MissingPermission")
    fun startStreaming(): Boolean {
        if (isStreaming.get()) return true

        try {
            val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            val bufferSize = minBufferSize.coerceAtLeast(CHUNK_SIZE_BYTES * 4)

            // Primary source is CAMCORDER (desk/far-field pickup), fallback to VOICE_RECOGNITION, then MIC
            val record = createAudioRecord(_currentSourceMode.value.audioSource, bufferSize)
            if (record == null) {
                Log.e(TAG, "Failed to initialize any AudioRecord source candidate")
                return false
            }
            audioRecord = record

            val activeRecord = audioRecord ?: return false
            val sessionId = activeRecord.audioSessionId

            // Hardware Noise Suppression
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

            // Hardware Acoustic Echo Cancellation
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

            // Optional AGC for natural voice leveling
            if (AutomaticGainControl.isAvailable()) {
                try {
                    gainControl = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
                    Log.i(TAG, "Hardware AutomaticGainControl enabled")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not enable AutomaticGainControl", e)
                }
            }

            // Initialize hardware Opus encoder wrapper (48kHz mono @ 48 kbps)
            opusEncoder = OpusEncoderWrapper(SAMPLE_RATE, 1, 48000)

            activeRecord.startRecording()
            isStreaming.set(true)
            _isStreamingFlow.value = true

            streamingJob = scope.launch {
                val shortBuffer = ShortArray(CHUNK_SAMPLES)
                val byteBuffer = ByteBuffer.allocate(CHUNK_SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                var chunkCounter = 0
                var captureStalled: String? = null

                capture@ while (isActive && isStreaming.get()) {
                    var offset = 0
                    var zeroReads = 0
                    while (offset < shortBuffer.size && isActive && isStreaming.get()) {
                        val samplesRead = activeRecord.read(shortBuffer, offset, shortBuffer.size - offset)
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
                    if (offset == shortBuffer.size) {
                        chunkCounter++
                        val currentGain = _gainFactor.value
                        val gateEnabled = _isNoiseGateEnabled.value

                        // Compute raw RMS of the incoming chunk before gain to evaluate ambient noise floor
                        var rawSumSquares = 0.0
                        for (i in 0 until shortBuffer.size) {
                            val rawSample = shortBuffer[i]
                            rawSumSquares += rawSample.toLong() * rawSample.toLong()
                        }
                        val rawRms = Math.sqrt(rawSumSquares / shortBuffer.size)

                        // Soft noise gate: smoothly roll off silence/ambient noise floor below 35 RMS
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
                            // Soft-knee limiter: smooth analog saturation above +/- 28000 to prevent digital clipping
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
                            val codecState = if (opusEncoder?.isAvailable() == true) "Opus (compressed)" else "PCM (fallback)"
                            Log.d(TAG, "Mic captured: chunk=$chunkCounter, RMS=${String.format("%.1f", rms)} (raw=${String.format("%.1f", rawRms)}), gain=${String.format(java.util.Locale.US, "%.2f", currentGain)}x, NS=${_isNoiseSuppressionEnabled.value}, AEC=${_isEchoCancellationEnabled.value}, gate=$gateEnabled, codec=$codecState")
                        }

                        val encoder = opusEncoder
                        val encodedSize = if (encoder != null && encoder.isAvailable()) {
                            encoder.encode(shortBuffer, opusPacketBuffer, 1)
                        } else {
                            -1
                        }

                        if (encodedSize > 0) {
                            // Wire prefix 0x01: Opus compressed frame (~80-120 bytes)
                            onAudioChunk(opusPacketBuffer, 0, 1 + encodedSize)
                        } else {
                            // Fallback wire prefix 0x00: Raw 16-bit PCM (1920 bytes)
                            var offset = 1
                            for (i in 0 until shortBuffer.size) {
                                val sample = shortBuffer[i].toInt()
                                pcmPacketBuffer[offset++] = (sample and 0xFF).toByte()
                                pcmPacketBuffer[offset++] = ((sample shr 8) and 0xFF).toByte()
                            }
                            onAudioChunk(pcmPacketBuffer, 0, 1 + CHUNK_SIZE_BYTES)
                        }
                    }
                }

                val stallReason = captureStalled
                if (stallReason != null && isStreaming.get()) {
                    Log.w(TAG, "Capture stalled: $stallReason")
                    isStreaming.set(false)
                    _isStreamingFlow.value = false
                    _micLevel.value = 0f
                    releaseResources()
                    onCaptureStalled(stallReason)
                }
            }

            Log.i(TAG, "Started clean microphone streaming (48kHz mono, Opus/PCM adaptive)")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio recording", e)
            stopStreaming()
            return false
        }
    }

    fun stopStreaming() {
        isStreaming.set(false)
        _isStreamingFlow.value = false
        _micLevel.value = 0f

        streamingJob?.cancel()
        streamingJob = null

        releaseResources()
        Log.i(TAG, "Stopped microphone streaming and released DSP effects")
    }

    private fun releaseResources() {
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
            audioRecord?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioRecord", e)
        }
        try {
            audioRecord?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing AudioRecord", e)
        }
        audioRecord = null
    }

    fun isLive(): Boolean = isStreaming.get()
}

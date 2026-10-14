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
import android.media.AudioManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PhoneMicStreamer(
    private val context: Context,
    private val onAudioChunk: (ByteArray) -> Unit
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioRecord: AudioRecord? = null
    private var gainControl: AutomaticGainControl? = null
    private var opusEncoder: OpusEncoderWrapper? = null
    private var streamingJob: Job? = null
    private val isStreaming = AtomicBoolean(false)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    companion object {
        private const val TAG = "PhoneMicStreamer"
        const val SAMPLE_RATE = 48000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        // 960 samples @ 48kHz = 20ms of audio, 16-bit mono = 1920 bytes
        const val CHUNK_SAMPLES = 960
        const val CHUNK_SIZE_BYTES = CHUNK_SAMPLES * 2
    }

    @SuppressLint("MissingPermission")
    fun startStreaming(): Boolean {
        if (isStreaming.get()) return true

        try {
            val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            val bufferSize = minBufferSize.coerceAtLeast(CHUNK_SIZE_BYTES * 4)

            // Standard MIC captures full 48kHz wideband audio without telephony echo gating
            val record = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize with MIC, falling back to VOICE_RECOGNITION")
                val fallbackRecord = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    CHANNEL_CONFIG,
                    AUDIO_FORMAT,
                    bufferSize
                )
                if (fallbackRecord.state != AudioRecord.STATE_INITIALIZED) {
                    fallbackRecord.release()
                    return false
                }
                audioRecord = fallbackRecord
            } else {
                audioRecord = record
            }

            val activeRecord = audioRecord ?: return false
            val sessionId = activeRecord.audioSessionId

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

            streamingJob = scope.launch {
                val shortBuffer = ShortArray(CHUNK_SAMPLES)
                val byteBuffer = ByteBuffer.allocate(CHUNK_SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                var chunkCounter = 0
                while (isActive && isStreaming.get()) {
                    var offset = 0
                    while (offset < shortBuffer.size && isActive && isStreaming.get()) {
                        val samplesRead = activeRecord.read(shortBuffer, offset, shortBuffer.size - offset)
                        if (samplesRead > 0) {
                            offset += samplesRead
                        } else if (samplesRead < 0) {
                            Log.w(TAG, "AudioRecord read error: $samplesRead")
                            break
                        }
                    }
                    if (offset == shortBuffer.size) {
                        chunkCounter++
                        var sumSquares = 0.0
                        for (i in 0 until shortBuffer.size) {
                            val sample = shortBuffer[i]
                            sumSquares += sample.toLong() * sample.toLong()
                        }
                        val rms = Math.sqrt(sumSquares / shortBuffer.size)
                        if (chunkCounter % 2 == 0) {
                            _micLevel.value = (rms / 2500.0).toFloat().coerceIn(0f, 1f)
                        }
                        if (chunkCounter % 50 == 0) {
                            val codecState = if (opusEncoder?.isAvailable() == true) "Opus (compressed)" else "PCM (fallback)"
                            Log.d(TAG, "Mic captured: chunk=$chunkCounter, RMS=${String.format("%.1f", rms)}, codec=$codecState")
                        }

                        val encoder = opusEncoder
                        val opusBytes = if (encoder != null && encoder.isAvailable()) {
                            encoder.encode(shortBuffer)
                        } else {
                            null
                        }

                        if (opusBytes != null && opusBytes.isNotEmpty()) {
                            // Wire prefix 0x01: Opus compressed frame (~80-120 bytes)
                            val packet = ByteArray(1 + opusBytes.size)
                            packet[0] = 0x01
                            System.arraycopy(opusBytes, 0, packet, 1, opusBytes.size)
                            onAudioChunk(packet)
                        } else {
                            // Fallback wire prefix 0x00: Raw 16-bit PCM (1920 bytes)
                            byteBuffer.clear()
                            for (i in 0 until shortBuffer.size) {
                                byteBuffer.putShort(shortBuffer[i])
                            }
                            val packet = ByteArray(1 + CHUNK_SIZE_BYTES)
                            packet[0] = 0x00
                            System.arraycopy(byteBuffer.array(), 0, packet, 1, CHUNK_SIZE_BYTES)
                            onAudioChunk(packet)
                        }
                    }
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
        if (!isStreaming.getAndSet(false)) return

        _micLevel.value = 0f
        streamingJob?.cancel()
        streamingJob = null

        try {
            opusEncoder?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing Opus encoder", e)
        }
        opusEncoder = null

        try {
            gainControl?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing audio effects", e)
        }
        gainControl = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioRecord", e)
        }
        audioRecord = null
        Log.i(TAG, "Stopped microphone streaming and released DSP effects")
    }

    fun isLive(): Boolean = isStreaming.get()
}

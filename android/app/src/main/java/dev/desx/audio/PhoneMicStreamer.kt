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

class PhoneMicStreamer(
    private val context: Context,
    private val onAudioChunk: (ByteArray) -> Unit
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioRecord: AudioRecord? = null
    private var gainControl: AutomaticGainControl? = null
    private var streamingJob: Job? = null
    private val isStreaming = AtomicBoolean(false)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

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
                        byteBuffer.clear()
                        var sumSquares = 0.0
                        for (i in 0 until shortBuffer.size) {
                            val sample = shortBuffer[i]
                            byteBuffer.putShort(sample)
                            sumSquares += sample.toLong() * sample.toLong()
                        }
                        if (chunkCounter % 50 == 0) {
                            val rms = Math.sqrt(sumSquares / shortBuffer.size)
                            Log.d(TAG, "Mic captured: chunk=$chunkCounter, RMS=${String.format("%.1f", rms)}")
                        }
                        onAudioChunk(byteBuffer.array().copyOf())
                    }
                }
            }

            Log.i(TAG, "Started clean microphone streaming (48kHz mono 16-bit, hardware filtered)")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start audio recording", e)
            stopStreaming()
            return false
        }
    }

    fun stopStreaming() {
        if (!isStreaming.getAndSet(false)) return

        streamingJob?.cancel()
        streamingJob = null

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

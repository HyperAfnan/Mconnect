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
        const val CHUNK_SIZE_BYTES = 1920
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
                val buffer = ByteArray(CHUNK_SIZE_BYTES)
                var chunkCounter = 0
                while (isActive && isStreaming.get()) {
                    var offset = 0
                    while (offset < buffer.size && isActive && isStreaming.get()) {
                        val bytesRead = activeRecord.read(buffer, offset, buffer.size - offset)
                        if (bytesRead > 0) {
                            offset += bytesRead
                        } else if (bytesRead < 0) {
                            Log.w(TAG, "AudioRecord read error: $bytesRead")
                            break
                        }
                    }
                    if (offset == buffer.size) {
                        chunkCounter++
                        if (chunkCounter % 50 == 0) {
                            var sumSquares = 0.0
                            for (i in 0 until buffer.size step 2) {
                                val s = ((buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)).toShort()
                                sumSquares += s * s
                            }
                            val rms = Math.sqrt(sumSquares / (buffer.size / 2))
                            Log.d(TAG, "Mic captured: chunk=$chunkCounter, RMS=${String.format("%.1f", rms)}")
                        }
                        onAudioChunk(buffer.copyOf())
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

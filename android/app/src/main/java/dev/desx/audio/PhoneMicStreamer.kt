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

class PhoneMicStreamer(
    private val onAudioChunk: (ByteArray) -> Unit
) {
    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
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

            // VOICE_COMMUNICATION enables platform VoIP DSP, hardware echo cancellation & noise suppression
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize with VOICE_COMMUNICATION, falling back to MIC")
                // Fallback if device doesn't support VOICE_COMMUNICATION
                val fallbackRecord = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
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

            // Attach hardware noise suppression if available
            if (NoiseSuppressor.isAvailable()) {
                try {
                    noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
                    Log.i(TAG, "Hardware NoiseSuppressor enabled")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not enable NoiseSuppressor", e)
                }
            }

            // Attach hardware echo cancellation if available
            if (AcousticEchoCanceler.isAvailable()) {
                try {
                    echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
                    Log.i(TAG, "Hardware AcousticEchoCanceler enabled")
                } catch (e: Exception) {
                    Log.w(TAG, "Could not enable AcousticEchoCanceler", e)
                }
            }

            // Attach automatic gain control if available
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
            noiseSuppressor?.release()
            echoCanceler?.release()
            gainControl?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing audio effects", e)
        }
        noiseSuppressor = null
        echoCanceler = null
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

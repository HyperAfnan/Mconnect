package dev.desx.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

class PhoneMicStreamer(
    private val onAudioChunk: (ByteArray) -> Unit
) {
    private var audioRecord: AudioRecord? = null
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
            val bufferSize = minBufferSize.coerceAtLeast(CHUNK_SIZE_BYTES * 2)

            val record = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                bufferSize
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                record.release()
                return false
            }

            audioRecord = record
            record.startRecording()
            isStreaming.set(true)

            streamingJob = scope.launch {
                val buffer = ByteArray(CHUNK_SIZE_BYTES)
                while (isActive && isStreaming.get()) {
                    val bytesRead = record.read(buffer, 0, buffer.size)
                    if (bytesRead > 0) {
                        onAudioChunk(buffer.copyOf(bytesRead))
                    }
                }
            }

            Log.i(TAG, "Started streaming microphone audio (48kHz mono 16-bit)")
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
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioRecord", e)
        }
        audioRecord = null
        Log.i(TAG, "Stopped microphone streaming")
    }

    fun isLive(): Boolean = isStreaming.get()
}

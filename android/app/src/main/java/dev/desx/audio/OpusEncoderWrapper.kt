package dev.desx.audio

import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log

class OpusEncoderWrapper(
    private val sampleRate: Int = 48000,
    private val channelCount: Int = 1,
    private val bitrate: Int = 48000
) {
    private var codec: MediaCodec? = null
    private var isInitialized = false

    companion object {
        private const val TAG = "OpusEncoderWrapper"
    }

    init {
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, sampleRate, channelCount).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_COMPLEXITY, 5) // Low latency / lightweight
            }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            codec = encoder
            isInitialized = true
            Log.i(TAG, "Hardware/MediaCodec Opus encoder successfully initialized at $bitrate bps")
        } catch (e: Exception) {
            Log.w(TAG, "Hardware Opus encoder unavailable on this device, falling back to clean PCM: ${e.message}")
            codec = null
            isInitialized = false
        }
    }

    private val bufferInfo = MediaCodec.BufferInfo()

    fun isAvailable(): Boolean = isInitialized && codec != null

    fun encode(pcmSamples: ShortArray, dest: ByteArray, destOffset: Int): Int {
        val encoder = codec ?: return -1
        try {
            val inputBufferIndex = encoder.dequeueInputBuffer(2000)
            if (inputBufferIndex >= 0) {
                val inputBuffer = encoder.getInputBuffer(inputBufferIndex) ?: return -1
                inputBuffer.clear()
                val shortBuffer = inputBuffer.asShortBuffer()
                shortBuffer.put(pcmSamples)
                val bytesSize = pcmSamples.size * 2
                encoder.queueInputBuffer(inputBufferIndex, 0, bytesSize, System.nanoTime() / 1000, 0)
            }

            val outputBufferIndex = encoder.dequeueOutputBuffer(bufferInfo, 2000)
            if (outputBufferIndex >= 0) {
                val outputBuffer = encoder.getOutputBuffer(outputBufferIndex) ?: return -1
                val size = bufferInfo.size
                if (size > 0 && destOffset + size <= dest.size) {
                    outputBuffer.position(bufferInfo.offset)
                    outputBuffer.get(dest, destOffset, size)
                    encoder.releaseOutputBuffer(outputBufferIndex, false)
                    return size
                }
                encoder.releaseOutputBuffer(outputBufferIndex, false)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error encoding Opus frame", e)
        }
        return -1
    }

    fun encode(pcmSamples: ShortArray): ByteArray? {
        val temp = ByteArray(2048)
        val size = encode(pcmSamples, temp, 0)
        return if (size > 0) temp.copyOf(size) else null
    }

    fun release() {
        try {
            codec?.stop()
            codec?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing Opus encoder", e)
        }
        codec = null
        isInitialized = false
    }
}

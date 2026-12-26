package dev.desx.audio

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class PendingPcmQueue(private val maxFrames: Int) {
    private val lock = Any()
    private val queue = ArrayDeque<ShortArray>(maxFrames)

    /**
     * Enqueues a PCM frame, dropping the oldest queued frame when full so live
     * capture latency stays bounded without interleaving raw PCM mid-stream.
     *
     * @return `true` if enqueued without dropping, `false` if the oldest frame was dropped.
     */
    fun enqueue(frame: ShortArray): Boolean {
        synchronized(lock) {
            var dropped = false
            if (queue.size >= maxFrames) {
                queue.pollFirst()
                dropped = true
            }
            queue.addLast(frame)
            return !dropped
        }
    }

    fun poll(): ShortArray? {
        synchronized(lock) {
            return queue.pollFirst()
        }
    }

    fun clear() {
        synchronized(lock) {
            queue.clear()
        }
    }

    fun size(): Int {
        synchronized(lock) {
            return queue.size
        }
    }
}

internal fun shouldEmitOutputBuffer(
    flags: Int,
    size: Int,
    codecConfigFlag: Int = MediaCodec.BUFFER_FLAG_CODEC_CONFIG
): Boolean {
    if (size <= 0) return false
    if ((flags and codecConfigFlag) != 0) return false
    return true
}

/**
 * Asynchronous `MediaCodec.Callback` wrapper for low-latency Opus encoding.
 *
 * All `MediaCodec` operations run on a dedicated `HandlerThread` so output format
 * changes (`INFO_OUTPUT_FORMAT_CHANGED` / `onOutputFormatChanged`) never trigger
 * mid-stream PCM fallback or frame shifts, and buffer ownership never crosses threads.
 */
class OpusEncoderWrapper(
    private val sampleRate: Int = 48000,
    private val channelCount: Int = 1,
    private val bitrate: Int = 48000,
    private val framePrefix: Byte = 0x01,
    private val includeSeqByte: Boolean = false,
    private val onEncodedFrame: (ByteArray, Int, Int) -> Unit
) {
    private var codec: MediaCodec? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null

    private val isInitialized = AtomicBoolean(false)
    private val released = AtomicBoolean(false)
    private val drainScheduled = AtomicBoolean(false)

    private val pendingPcmQueue = PendingPcmQueue(MAX_PENDING_FRAMES)

    // Touched strictly on handlerThread.
    private val availableInputIndices = ArrayDeque<Int>()
    private val headerSize = if (includeSeqByte) 2 else 1
    private var seq: Int = 0
    private val opusPacketBuffer = ByteArray(headerSize + MAX_OPUS_PACKET_BYTES).apply { this[0] = framePrefix }

    companion object {
        private const val TAG = "OpusEncoderWrapper"
        private const val MAX_PENDING_FRAMES = 4
        private const val MAX_OPUS_PACKET_BYTES = 2048
        private const val RELEASE_TIMEOUT_MS = 2000L
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
            if (released.get() || index < 0) return
            availableInputIndices.addLast(index)
            drainInputOnHandler()
        }

        override fun onOutputBufferAvailable(
            codec: MediaCodec,
            index: Int,
            info: MediaCodec.BufferInfo
        ) {
            if (released.get() || index < 0) return
            try {
                if (!shouldEmitOutputBuffer(info.flags, info.size)) {
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        Log.d(TAG, "Skipping Opus codec-config buffer (${info.size} bytes)")
                    }
                    return
                }
                val outputBuffer = codec.getOutputBuffer(index) ?: return
                val size = info.size
                if (headerSize + size > opusPacketBuffer.size) {
                    Log.w(TAG, "Dropping oversized Opus packet ($size bytes)")
                    return
                }
                if (includeSeqByte) {
                    opusPacketBuffer[1] = (seq and 0xFF).toByte()
                    seq = (seq + 1) and 0xFF
                }
                outputBuffer.position(info.offset)
                outputBuffer.get(opusPacketBuffer, headerSize, size)
                onEncodedFrame(opusPacketBuffer, 0, headerSize + size)
            } catch (e: Exception) {
                Log.w(TAG, "Error handling encoded Opus output buffer", e)
            } finally {
                try {
                    codec.releaseOutputBuffer(index, false)
                } catch (e: Exception) {
                    Log.w(TAG, "Error releasing Opus output buffer", e)
                }
            }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            Log.w(TAG, "Async Opus encoder error; falling back to PCM: ${e.diagnosticInfo}", e)
            isInitialized.set(false)
            availableInputIndices.clear()
            pendingPcmQueue.clear()
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            Log.i(TAG, "Opus encoder output format changed: $format")
        }
    }

    init {
        var thread: HandlerThread? = null
        var encoder: MediaCodec? = null
        try {
            thread = HandlerThread("OpusEncoderCallback").apply { start() }
            val callbackHandler = Handler(thread.looper)

            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_OPUS,
                sampleRate,
                channelCount
            ).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_COMPLEXITY, 5) // Low latency / lightweight
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            encoder.setCallback(callback, callbackHandler)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

            // Publish handles and mark initialized BEFORE start() so initial
            // onInputBufferAvailable(0..N-1) callbacks fired immediately on start
            // are never dropped and starving the encoder.
            handlerThread = thread
            handler = callbackHandler
            codec = encoder
            isInitialized.set(true)
            encoder.start()
            Log.i(TAG, "Async MediaCodec Opus encoder initialized at $bitrate bps")
        } catch (e: Exception) {
            Log.w(
                TAG,
                "Hardware Opus encoder unavailable on this device, falling back to clean PCM: ${e.message}"
            )
            try {
                encoder?.release()
            } catch (_: Exception) {
            }
            thread?.quitSafely()
            codec = null
            handler = null
            handlerThread = null
            isInitialized.set(false)
            released.set(true)
        }
    }

    fun isAvailable(): Boolean = !released.get() && isInitialized.get() && codec != null

    /**
     * Submits a 20 ms PCM frame to the asynchronous encoder.
     *
     * @return `true` if accepted by the active async encoder (caller should NOT
     * emit raw PCM fallback), or `false` if the encoder is unavailable/released.
     */
    fun submitFrame(pcmSamples: ShortArray): Boolean {
        if (!isAvailable()) return false
        val callbackHandler = handler ?: return false

        val queuedWithoutDrop = pendingPcmQueue.enqueue(pcmSamples.copyOf())
        if (!queuedWithoutDrop) {
            Log.w(TAG, "Opus input queue full; dropped oldest frame to bound latency")
        }

        if (drainScheduled.compareAndSet(false, true)) {
            val posted = callbackHandler.post {
                drainScheduled.set(false)
                drainInputOnHandler()
            }
            if (!posted) {
                drainScheduled.set(false)
                return false
            }
        }
        return true
    }

    private fun drainInputOnHandler() {
        val encoder = codec ?: return
        while (!released.get() && isInitialized.get() && availableInputIndices.isNotEmpty()) {
            val pcm = pendingPcmQueue.poll() ?: break
            val inputIndex = availableInputIndices.removeFirst()
            try {
                val inputBuffer = encoder.getInputBuffer(inputIndex) ?: continue
                inputBuffer.clear()
                inputBuffer.asShortBuffer().put(pcm)
                val bytesSize = pcm.size * 2
                encoder.queueInputBuffer(
                    inputIndex,
                    0,
                    bytesSize,
                    System.nanoTime() / 1000L,
                    0
                )
            } catch (e: Exception) {
                Log.w(TAG, "Error queueing Opus input buffer; falling back to PCM", e)
                isInitialized.set(false)
                availableInputIndices.clear()
                pendingPcmQueue.clear()
                return
            }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        isInitialized.set(false)
        pendingPcmQueue.clear()

        val callbackHandler = handler
        val thread = handlerThread
        handler = null
        handlerThread = null

        val cleanup = {
            availableInputIndices.clear()
            val encoder = codec
            codec = null
            if (encoder != null) {
                try {
                    encoder.stop()
                } catch (e: Exception) {
                    Log.w(TAG, "Error stopping Opus encoder", e)
                }
                try {
                    encoder.release()
                } catch (e: Exception) {
                    Log.w(TAG, "Error releasing Opus encoder", e)
                }
            }
        }

        if (callbackHandler == null || thread == null) {
            cleanup()
            return
        }

        if (Thread.currentThread() === thread) {
            cleanup()
            thread.quitSafely()
            return
        }

        val latch = CountDownLatch(1)
        val posted = callbackHandler.post {
            try {
                cleanup()
            } finally {
                latch.countDown()
            }
        }
        if (posted) {
            try {
                if (!latch.await(RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    Log.w(TAG, "Timed out waiting for Opus encoder release on callback thread")
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        } else {
            cleanup()
        }
        thread.quitSafely()
    }
}

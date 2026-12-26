package dev.desx.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class BoundedPacketQueue(private val maxPackets: Int) {
    private val lock = Any()
    private val queue = ArrayDeque<ByteArray>(maxPackets)

    fun push(packet: ByteArray): Boolean {
        synchronized(lock) {
            var dropped = false
            if (queue.size >= maxPackets) {
                queue.pollFirst()
                dropped = true
            }
            queue.addLast(packet)
            return !dropped
        }
    }

    fun poll(): ByteArray? {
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

/**
 * Low-latency async Opus decoder + [AudioTrack] player for `0x02` PC -> Phone
 * audio bridge frames (48 kHz stereo, 20 ms Opus packets).
 */
class PcAudioPlayer(
    private val context: Context,
    private val onNoisyDisconnect: () -> Unit = {}
) {
    private var codec: MediaCodec? = null
    private var audioTrack: AudioTrack? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var noisyReceiverRegistered = false

    private val running = AtomicBoolean(false)
    private val packetQueue = BoundedPacketQueue(MAX_QUEUED_PACKETS)
    // Touched strictly on handlerThread.
    private val availableInputIndices = ArrayDeque<Int>()
    private var pcmScratch = ByteArray(STEREO_FRAME_BYTES)

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && running.get()) {
                Log.i(TAG, "Audio output becoming noisy (headset disconnected); stopping PC playback")
                onNoisyDisconnect()
            }
        }
    }

    companion object {
        private const val TAG = "PcAudioPlayer"
        const val FRAME_PC_TO_PHONE: Byte = 0x02
        private const val SAMPLE_RATE = 48000
        private const val CHANNELS = 2
        private const val STEREO_FRAME_BYTES = 960 * CHANNELS * 2 // 3,840 B
        private const val MAX_QUEUED_PACKETS = 8 // 160 ms ceiling
        private const val RELEASE_TIMEOUT_MS = 2000L
    }

    private val codecCallback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
            if (!running.get() || index < 0) return
            availableInputIndices.addLast(index)
            drainInputOnHandler()
        }

        override fun onOutputBufferAvailable(
            codec: MediaCodec,
            index: Int,
            info: MediaCodec.BufferInfo
        ) {
            if (!running.get() || index < 0) return
            try {
                if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    val outBuf = codec.getOutputBuffer(index) ?: return
                    if (pcmScratch.size < info.size) {
                        pcmScratch = ByteArray(info.size)
                    }
                    outBuf.position(info.offset)
                    outBuf.get(pcmScratch, 0, info.size)
                    audioTrack?.write(pcmScratch, 0, info.size, AudioTrack.WRITE_NON_BLOCKING)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error writing decoded PC audio to AudioTrack", e)
            } finally {
                runCatching { codec.releaseOutputBuffer(index, false) }
            }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            Log.w(TAG, "Opus decoder error: ${e.diagnosticInfo}", e)
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            Log.d(TAG, "Opus decoder format changed: $format")
        }
    }

    fun start(): Boolean {
        if (running.getAndSet(true)) return true
        packetQueue.clear()

        return try {
            val thread = HandlerThread("PcAudioPlayer").also { it.start() }
            val h = Handler(thread.looper)
            handlerThread = thread
            handler = h

            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(STEREO_FRAME_BYTES * 3)

            val trackBuilder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf.coerceAtLeast(STEREO_FRAME_BYTES * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                trackBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            val track = trackBuilder.build()
            track.play()
            audioTrack = track

            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, SAMPLE_RATE, CHANNELS)
            // Standard OpusHead Identification Header for 48 kHz stereo (pre-skip 312 samples).
            val opusHead = ByteBuffer.allocate(19).apply {
                order(java.nio.ByteOrder.LITTLE_ENDIAN)
                put("OpusHead".toByteArray(Charsets.US_ASCII))
                put(1.toByte()) // version
                put(CHANNELS.toByte()) // channels
                putShort(312.toShort()) // pre-skip
                putInt(SAMPLE_RATE) // input sample rate
                putShort(0.toShort()) // output gain
                put(0.toByte()) // channel mapping family
                flip()
            }
            val preSkipBytes = ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(6_500_000L).apply { flip() }
            val seekPreRollBytes = ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(80_000_000L).apply { flip() }
            format.setByteBuffer("csd-0", opusHead)
            format.setByteBuffer("csd-1", preSkipBytes)
            format.setByteBuffer("csd-2", seekPreRollBytes)

            val mc = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            mc.setCallback(codecCallback, h)
            mc.configure(format, null, null, 0)
            mc.start()
            codec = mc

            if (!noisyReceiverRegistered) {
                context.applicationContext.registerReceiver(
                    noisyReceiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
                )
                noisyReceiverRegistered = true
            }
            Log.i(TAG, "PcAudioPlayer started (48 kHz stereo Opus -> AudioTrack)")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start PcAudioPlayer", e)
            stop()
            false
        }
    }

    /** Enqueues a `[0x02, seq, opus_bytes...]` binary frame from WebSocket. */
    fun enqueueWireFrame(raw: ByteArray) {
        if (!running.get() || raw.size <= 2 || raw[0] != FRAME_PC_TO_PHONE) return
        val opusPayload = raw.copyOfRange(2, raw.size)
        packetQueue.push(opusPayload)
        handler?.post { drainInputOnHandler() }
    }

    private fun drainInputOnHandler() {
        val mc = codec ?: return
        while (running.get() && availableInputIndices.isNotEmpty()) {
            val packet = packetQueue.poll() ?: break
            val idx = availableInputIndices.pollFirst() ?: break
            try {
                val inBuf = mc.getInputBuffer(idx) ?: continue
                inBuf.clear()
                if (packet.size <= inBuf.remaining()) {
                    inBuf.put(packet)
                    mc.queueInputBuffer(idx, 0, packet.size, System.nanoTime() / 1000L, 0)
                } else {
                    mc.queueInputBuffer(idx, 0, 0, 0L, 0)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error queueing Opus packet for decode", e)
            }
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        packetQueue.clear()

        if (noisyReceiverRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }

        val h = handler
        val thread = handlerThread
        val mc = codec
        val track = audioTrack
        codec = null
        audioTrack = null
        handler = null
        handlerThread = null

        if (h != null && thread != null) {
            val latch = CountDownLatch(1)
            val posted = h.post {
                availableInputIndices.clear()
                runCatching { mc?.stop() }
                runCatching { mc?.release() }
                latch.countDown()
            }
            if (posted) {
                runCatching { latch.await(RELEASE_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
            }
            thread.quitSafely()
        } else {
            runCatching { mc?.stop() }
            runCatching { mc?.release() }
        }

        runCatching { track?.pause() }
        runCatching { track?.flush() }
        runCatching { track?.release() }
        Log.i(TAG, "PcAudioPlayer stopped")
    }
}

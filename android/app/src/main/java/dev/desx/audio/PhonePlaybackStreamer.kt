package dev.desx.audio

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures Android playback audio (Android 10+ / API 29+) via [AudioPlaybackCaptureConfiguration],
 * encodes 48 kHz stereo Opus frames (`0x03` header + wrapping `seq`), and streams them over WSS.
 *
 * Requires an active [MediaProjection] consent result from the user and excludes MConnect's own UID
 * to prevent audio feedback loops.
 */
class PhonePlaybackStreamer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onSendFrame: (ByteArray, Int, Int) -> Unit,
    private val onProjectionStateChanged: (Boolean) -> Unit,
    private val onStopped: () -> Unit = {}
) {
    private val lifecycleMutex = Mutex()
    private val streaming = AtomicBoolean(false)
    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var opusEncoder: OpusEncoderWrapper? = null
    private var captureJob: Job? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system/user")
            scope.launch {
                stop()
                onProjectionStateChanged(false)
                onStopped()
            }
        }
    }

    companion object {
        private const val TAG = "PhonePlaybackStreamer"
        const val FRAME_PHONE_TO_PC: Byte = 0x03
        private const val SAMPLE_RATE = 48000
        private const val CHANNELS = 2
        private const val FRAME_SAMPLES_PER_CH = 960 // 20 ms @ 48 kHz
        private const val TOTAL_SAMPLES_PER_FRAME = FRAME_SAMPLES_PER_CH * CHANNELS // 1,920 shorts
    }

    fun isProjectionReady(): Boolean = mediaProjection != null

    fun isStreaming(): Boolean = streaming.get()

    /** Stores the granted [MediaProjection] token after FGS promotion with `mediaProjection` type. */
    fun attachProjection(resultCode: Int, data: Intent): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
            val proj = mgr.getMediaProjection(resultCode, data) ?: return false
            proj.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
            mediaProjection = proj
            onProjectionStateChanged(true)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to acquire MediaProjection", e)
            onProjectionStateChanged(false)
            false
        }
    }

    fun releaseProjection() {
        val proj = mediaProjection
        mediaProjection = null
        runCatching { proj?.unregisterCallback(projectionCallback) }
        runCatching { proj?.stop() }
        onProjectionStateChanged(false)
    }

    @SuppressLint("MissingPermission")
    suspend fun start(bitrateKbps: Int = 96): Boolean = lifecycleMutex.withLock {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Log.w(TAG, "AudioPlaybackCapture requires Android 10 (API 29)+")
            return false
        }
        val proj = mediaProjection ?: return false
        if (streaming.get()) return true

        return try {
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(Process.myUid())
                .build()

            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(TOTAL_SAMPLES_PER_FRAME * 4)

            val record = AudioRecord.Builder()
                .setAudioFormat(audioFormat)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setBufferSizeInBytes(minBuf)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                Log.e(TAG, "AudioPlaybackCapture AudioRecord failed to initialize")
                return false
            }

            val encoder = OpusEncoderWrapper(
                sampleRate = SAMPLE_RATE,
                channelCount = CHANNELS,
                bitrate = bitrateKbps.coerceIn(32, 256) * 1000,
                framePrefix = FRAME_PHONE_TO_PC,
                includeSeqByte = true,
                onEncodedFrame = onSendFrame
            )
            if (!encoder.isAvailable()) {
                encoder.release()
                record.release()
                Log.e(TAG, "Stereo Opus encoder failed to initialize")
                return false
            }

            record.startRecording()
            audioRecord = record
            opusEncoder = encoder
            streaming.set(true)

            captureJob = scope.launch(Dispatchers.IO) {
                val pcmBuf = ShortArray(TOTAL_SAMPLES_PER_FRAME)
                while (isActive && streaming.get()) {
                    val read = record.read(pcmBuf, 0, TOTAL_SAMPLES_PER_FRAME, AudioRecord.READ_BLOCKING)
                    if (read == TOTAL_SAMPLES_PER_FRAME) {
                        encoder.submitFrame(pcmBuf)
                    } else if (read < 0) {
                        Log.w(TAG, "AudioPlaybackCapture read error: $read")
                        break
                    }
                }
            }
            Log.i(TAG, "Started PhonePlaybackStreamer (48 kHz stereo Opus @ ${bitrateKbps} kbps)")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start PhonePlaybackStreamer", e)
            stopLocked()
            false
        }
    }

    suspend fun stop() = lifecycleMutex.withLock {
        stopLocked()
    }

    private suspend fun stopLocked() {
        streaming.set(false)
        val record = audioRecord
        val encoder = opusEncoder
        val job = captureJob
        audioRecord = null
        opusEncoder = null
        captureJob = null

        runCatching { record?.stop() }
        job?.cancel()
        runCatching { job?.join() }
        runCatching { record?.release() }
        runCatching { encoder?.release() }
    }
}

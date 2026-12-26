package dev.desx.camera

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class PhoneCameraStreamer(
    private val context: Context,
    private val onH264Chunk: (ByteArray, Int, Int) -> Unit,
    private val onError: (String) -> Unit = {}
) {
    companion object {
        private const val TAG = "PhoneCameraStreamer"
        private const val DEFAULT_WIDTH = 1920
        private const val DEFAULT_HEIGHT = 1080
        private const val DEFAULT_FPS = 30
        private const val DEFAULT_BITRATE = 4_000_000 // 4 Mbps
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var cameraControl: CameraControl? = null
    private var cameraInfo: CameraInfo? = null
    private var mediaCodec: MediaCodec? = null
    private var inputSurface: Surface? = null

    private var activeWidth = DEFAULT_WIDTH
    private var activeHeight = DEFAULT_HEIGHT
    private var activeFps = DEFAULT_FPS
    private var activeBitrate = DEFAULT_BITRATE

    private val isStreaming = AtomicBoolean(false)
    private val desiredGeneration = AtomicLong(0)
    private val lifecycleMutex = Mutex()

    // Guarded by lifecycleMutex.
    private var activeSessionGeneration: Long = 0L

    @Volatile
    private var encoderJob: Job? = null

    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val _isStreamingFlow = MutableStateFlow(false)
    val isStreamingFlow: StateFlow<Boolean> = _isStreamingFlow.asStateFlow()

    private val _lensFacingFlow = MutableStateFlow(CameraSelector.LENS_FACING_BACK)
    val lensFacingFlow: StateFlow<Int> = _lensFacingFlow.asStateFlow()

    private val _isTorchEnabledFlow = MutableStateFlow(false)
    val isTorchEnabledFlow: StateFlow<Boolean> = _isTorchEnabledFlow.asStateFlow()

    private val _zoomRatioFlow = MutableStateFlow(1.0f)
    val zoomRatioFlow: StateFlow<Float> = _zoomRatioFlow.asStateFlow()

    private var spsPpsBytes: ByteArray? = null

    fun startStreaming(
        lifecycleOwner: LifecycleOwner,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        fps: Int = DEFAULT_FPS,
        bitrate: Int = DEFAULT_BITRATE,
        lensFacing: Int = _lensFacingFlow.value
    ) {
        val myGeneration = desiredGeneration.incrementAndGet()
        scope.launch {
            lifecycleMutex.withLock {
                if (desiredGeneration.get() != myGeneration) return@withLock
                startLocked(myGeneration, lifecycleOwner, width, height, fps, bitrate, lensFacing)
            }
        }
    }

    private suspend fun startLocked(
        myGeneration: Long,
        lifecycleOwner: LifecycleOwner,
        width: Int,
        height: Int,
        fps: Int,
        bitrate: Int,
        lensFacing: Int
    ) {
        stopAndReleaseLocked()
        if (desiredGeneration.get() != myGeneration) return

        try {
            Log.i(TAG, "Initializing hardware MediaCodec H.264 encoder ${width}x${height} @ ${fps}fps...")
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1) // 1s keyframe interval
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                setInteger(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1000000 / fps)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_PREPEND_HEADER_TO_SYNC_FRAMES, 1)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
            }

            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            encoder.start()

            mediaCodec = encoder
            inputSurface = surface
            activeWidth = width
            activeHeight = height
            activeFps = fps
            activeBitrate = bitrate
            spsPpsBytes = null
            activeSessionGeneration = myGeneration
            isStreaming.set(true)
            _isStreamingFlow.value = true
            _lensFacingFlow.value = lensFacing

            encoderJob = scope.launch(Dispatchers.IO) {
                runEncoderOutputLoop(encoder, myGeneration)
            }

            val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
            cameraProviderFuture.addListener({
                if (desiredGeneration.get() != myGeneration || !isStreaming.get()) {
                    Log.d(TAG, "Ignoring stale CameraX provider callback for generation $myGeneration")
                    return@addListener
                }
                try {
                    val provider = cameraProviderFuture.get()
                    if (desiredGeneration.get() != myGeneration || !isStreaming.get()) return@addListener
                    cameraProvider = provider
                    bindCameraUseCases(lifecycleOwner, provider, surface, width, height, lensFacing)
                } catch (e: Exception) {
                    if (desiredGeneration.get() == myGeneration) {
                        Log.e(TAG, "Failed to bind camera use cases: ${e.message}", e)
                        stopStreaming()
                        onError("Failed to start camera: ${e.message}")
                    }
                }
            }, ContextCompat.getMainExecutor(context))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start camera streaming: ${e.message}", e)
            stopAndReleaseLocked()
            onError("Camera init error: ${e.message}")
        }
    }

    private fun bindCameraUseCases(
        lifecycleOwner: LifecycleOwner,
        provider: ProcessCameraProvider,
        surface: Surface,
        width: Int,
        height: Int,
        lensFacing: Int
    ) {
        provider.unbindAll()

        val cameraSelector = CameraSelector.Builder()
            .requireLensFacing(lensFacing)
            .build()

        val preview = Preview.Builder()
            .setTargetResolution(Size(width, height))
            .build()

        preview.setSurfaceProvider(cameraExecutor) { request ->
            if (isStreaming.get() && surface.isValid) {
                request.provideSurface(surface, cameraExecutor) {
                    Log.d(TAG, "Surface request completed")
                }
            } else {
                request.willNotProvideSurface()
            }
        }

        camera = provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview)
        cameraControl = camera?.cameraControl
        cameraInfo = camera?.cameraInfo

        // Reset torch and zoom state
        _isTorchEnabledFlow.value = false
        _zoomRatioFlow.value = 1.0f
        Log.i(TAG, "Camera bound to lifecycle (${width}x${height}) with lens: $lensFacing")
    }

    private fun runEncoderOutputLoop(encoder: MediaCodec, myGeneration: Long) {
        val bufferInfo = MediaCodec.BufferInfo()
        val chunkBuffer = ByteArray(256 * 1024)

        while (isStreaming.get() && desiredGeneration.get() == myGeneration && scope.isActive) {
            try {
                val outputBufferIndex = encoder.dequeueOutputBuffer(bufferInfo, 10_000) // 10ms timeout
                if (outputBufferIndex >= 0) {
                    try {
                        val outputBuffer = encoder.getOutputBuffer(outputBufferIndex)
                        if (outputBuffer != null && bufferInfo.size > 0) {
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)

                            val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            val isKeyFrame = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                            val length = bufferInfo.size
                            if (length <= chunkBuffer.size) {
                                outputBuffer.get(chunkBuffer, 0, length)

                                if (isConfig) {
                                    spsPpsBytes = chunkBuffer.copyOf(length)
                                    Log.d(TAG, "Cached SPS/PPS codec config ($length bytes)")
                                } else if (isKeyFrame && spsPpsBytes != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                                    val sps = spsPpsBytes!!
                                    val combined = ByteArray(sps.size + length)
                                    System.arraycopy(sps, 0, combined, 0, sps.size)
                                    System.arraycopy(chunkBuffer, 0, combined, sps.size, length)
                                    onH264Chunk(combined, 0, combined.size)
                                } else {
                                    onH264Chunk(chunkBuffer, 0, length)
                                }
                            } else {
                                val bigBuffer = ByteArray(length)
                                outputBuffer.get(bigBuffer, 0, length)
                                onH264Chunk(bigBuffer, 0, length)
                            }
                        }
                    } finally {
                        encoder.releaseOutputBuffer(outputBufferIndex, false)
                    }
                } else if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    Log.i(TAG, "Encoder output format changed: ${encoder.outputFormat}")
                }
            } catch (e: Exception) {
                if (isStreaming.get() && desiredGeneration.get() == myGeneration) {
                    Log.w(TAG, "Exception in encoder output loop: ${e.message}")
                }
                break
            }
        }
    }

    fun toggleTorch(enabled: Boolean? = null) {
        val next = enabled ?: !_isTorchEnabledFlow.value
        try {
            cameraControl?.enableTorch(next)
            _isTorchEnabledFlow.value = next
        } catch (e: Exception) {
            Log.w(TAG, "Failed to toggle torch: ${e.message}")
        }
    }

    fun switchLens(lifecycleOwner: LifecycleOwner) {
        val newLens = if (_lensFacingFlow.value == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        _lensFacingFlow.value = newLens

        val provider = cameraProvider ?: return
        val surface = inputSurface ?: return
        if (!isStreaming.get() || !surface.isValid) return

        try {
            bindCameraUseCases(lifecycleOwner, provider, surface, activeWidth, activeHeight, newLens)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to switch lens: ${e.message}")
        }
    }

    fun setZoomRatio(ratio: Float) {
        try {
            cameraControl?.setZoomRatio(ratio)
            _zoomRatioFlow.value = ratio
        } catch (e: Exception) {
            Log.w(TAG, "Failed to set zoom ratio: ${e.message}")
        }
    }

    /**
     * Non-blocking stop request safe from UI, disconnect, and service teardown paths.
     *
     * Unbinds CameraX and joins `encoderJob` strictly before stopping/releasing
     * `MediaCodec` and `inputSurface`, guarded by generation so a stale stop never
     * tears down a newer camera session.
     */
    fun stopStreaming() {
        val stopGeneration = desiredGeneration.incrementAndGet()
        isStreaming.set(false)
        _isStreamingFlow.value = false
        _isTorchEnabledFlow.value = false
        encoderJob?.cancel()

        scope.launch {
            lifecycleMutex.withLock {
                if (activeSessionGeneration <= stopGeneration) {
                    stopAndReleaseLocked()
                }
            }
        }
    }

    private suspend fun stopAndReleaseLocked() {
        isStreaming.set(false)
        _isStreamingFlow.value = false
        _isTorchEnabledFlow.value = false

        val provider = cameraProvider
        cameraProvider = null
        if (provider != null) {
            withContext(Dispatchers.Main) {
                try {
                    provider.unbindAll()
                } catch (_: Exception) {
                }
            }
        }

        val job = encoderJob
        encoderJob = null
        job?.cancel()
        job?.join()

        try {
            mediaCodec?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaCodec?.release()
        } catch (_: Exception) {
        }
        mediaCodec = null

        try {
            inputSurface?.release()
        } catch (_: Exception) {
        }
        inputSurface = null
        spsPpsBytes = null
        camera = null
        cameraControl = null
        cameraInfo = null
        activeSessionGeneration = 0L
        Log.i(TAG, "Stopped camera streaming and released resources")
    }
}

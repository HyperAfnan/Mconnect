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
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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

    private val isStreaming = AtomicBoolean(false)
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
        if (isStreaming.get()) {
            Log.w(TAG, "Camera streaming already active")
            return
        }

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
            isStreaming.set(true)
            _isStreamingFlow.value = true
            _lensFacingFlow.value = lensFacing

            // Start reading encoded output buffers
            encoderJob = scope.launch(Dispatchers.IO) {
                runEncoderOutputLoop(encoder)
            }

            // Bind CameraX
            val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
            cameraProviderFuture.addListener({
                try {
                    val provider = cameraProviderFuture.get()
                    cameraProvider = provider
                    bindCameraUseCases(lifecycleOwner, provider, surface, width, height, lensFacing)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to bind camera use cases: ${e.message}", e)
                    stopStreaming()
                    onError("Failed to start camera: ${e.message}")
                }
            }, ContextCompat.getMainExecutor(context))

        } catch (e: Exception) {
            Log.e(TAG, "Failed to start camera streaming: ${e.message}", e)
            stopStreaming()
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
        Log.i(TAG, "Camera bound to lifecycle with lens: $lensFacing")
    }

    private fun runEncoderOutputLoop(encoder: MediaCodec) {
        val bufferInfo = MediaCodec.BufferInfo()
        val chunkBuffer = ByteArray(256 * 1024)

        while (isStreaming.get()) {
            try {
                val outputBufferIndex = encoder.dequeueOutputBuffer(bufferInfo, 10_000) // 10ms timeout
                if (outputBufferIndex >= 0) {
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
                                Log.d(TAG, "Cached SPS/PPS codec config (${length} bytes)")
                            } else {
                                if (isKeyFrame && spsPpsBytes != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                                    // On older devices, prepend SPS/PPS before IDR frame if not automatic
                                    val sps = spsPpsBytes!!
                                    val combined = ByteArray(sps.size + length)
                                    System.arraycopy(sps, 0, combined, 0, sps.size)
                                    System.arraycopy(chunkBuffer, 0, combined, sps.size, length)
                                    onH264Chunk(combined, 0, combined.size)
                                } else {
                                    onH264Chunk(chunkBuffer, 0, length)
                                }
                            }
                        } else {
                            val bigBuffer = ByteArray(length)
                            outputBuffer.get(bigBuffer, 0, length)
                            onH264Chunk(bigBuffer, 0, length)
                        }
                    }
                    encoder.releaseOutputBuffer(outputBufferIndex, false)
                } else if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    Log.i(TAG, "Encoder output format changed: ${encoder.outputFormat}")
                }
            } catch (e: Exception) {
                if (isStreaming.get()) {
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
        try {
            bindCameraUseCases(lifecycleOwner, provider, surface, DEFAULT_WIDTH, DEFAULT_HEIGHT, newLens)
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

    fun stopStreaming() {
        if (!isStreaming.getAndSet(false)) return

        Log.i(TAG, "Stopping camera streaming and releasing resources")
        _isStreamingFlow.value = false
        _isTorchEnabledFlow.value = false

        encoderJob?.cancel()
        encoderJob = null

        try {
            cameraProvider?.unbindAll()
        } catch (ignored: Exception) {}

        try {
            mediaCodec?.stop()
            mediaCodec?.release()
        } catch (ignored: Exception) {}
        mediaCodec = null

        try {
            inputSurface?.release()
        } catch (ignored: Exception) {}
        inputSurface = null
        camera = null
        cameraControl = null
        cameraInfo = null
    }
}

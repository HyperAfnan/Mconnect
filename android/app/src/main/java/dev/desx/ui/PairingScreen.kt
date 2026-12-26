package dev.desx.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import dev.desx.connection.ConnectionStatus
import dev.desx.pairing.QrPayload
import dev.desx.ui.components.MConnectTopBar
import dev.desx.ui.components.TopBarTrailingAction
import java.nio.ByteBuffer
import java.util.concurrent.Executors

@Composable
fun PairingScreen(
    connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    lastErrorMessage: String? = null,
    onOpenMenu: () -> Unit = {},
    onBack: () -> Unit,
    onPairSuccess: (QrPayload) -> Unit,
    onCancelPairing: () -> Unit = {}
) {
    val context = LocalContext.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    var scannedPayload by remember { mutableStateOf<QrPayload?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var manualTokenText by remember { mutableStateOf("") }
    var showManualEntry by remember { mutableStateOf(false) }

    LaunchedEffect(connectionStatus, lastErrorMessage) {
        if (connectionStatus == ConnectionStatus.AUTH_FAILED) {
            scanError = lastErrorMessage ?: "Pairing failed: TLS handshake rejected, pairing code expired, or daemon unreachable."
            scannedPayload = null
        } else if (connectionStatus == ConnectionStatus.DISCONNECTED && scannedPayload != null) {
            scanError = lastErrorMessage ?: "Connection lost or server unreachable."
            scannedPayload = null
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Scaffold(
        topBar = {
            MConnectTopBar(
                title = "Pair new device",
                onOpenMenu = onOpenMenu,
                trailingAction = TopBarTrailingAction.Back(onClick = onBack)
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            val promptText = buildAnnotatedString {
                append("Run ")
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    append("mconnect pair")
                }
                append(" on your PC, then point the camera at the QR code.")
            }
            Text(
                text = promptText,
                fontSize = 14.sp,
                lineHeight = 21.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            // 280dp viewfinder with 190dp accent target frame matching v2 prototype
            Box(
                modifier = Modifier
                    .size(280.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (hasCameraPermission) {
                    CameraPreview(
                        isScanning = (scannedPayload == null),
                        onQrDetected = { raw ->
                            if (scannedPayload != null) return@CameraPreview
                            val result = QrPayload.parse(raw)
                            result.onSuccess { payload ->
                                if (payload.isExpired) {
                                    scanError = "QR code has expired. Run 'mconnect pair' again."
                                } else {
                                    scanError = null
                                    scannedPayload = payload
                                    onPairSuccess(payload)
                                }
                            }.onFailure {
                                scanError = "Invalid MConnect QR format"
                            }
                        }
                    )
                    Box(
                        modifier = Modifier
                            .size(190.dp)
                            .border(
                                width = 3.dp,
                                color = MaterialTheme.colorScheme.primary,
                                shape = RoundedCornerShape(20.dp)
                            )
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CameraAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "Camera permission required",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                            shape = RoundedCornerShape(24.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.height(48.dp)
                        ) {
                            Text(
                                text = "Grant permission",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            scanError?.let { err ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 14.sp
                    )
                }
            }

            scannedPayload?.let { payload ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp
                    )
                    Text(
                        text = "Approve this phone on ${payload.deviceName}…",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium,
                        fontSize = 14.sp
                    )
                    TextButton(onClick = {
                        scannedPayload = null
                        scanError = null
                        onCancelPairing()
                    }) {
                        Text(
                            text = "Cancel",
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 14.sp
                        )
                    }
                }
            }

            // Secondary manual JSON entry fallback for emulators or headless testing
            TextButton(onClick = { showManualEntry = !showManualEntry }) {
                Text(
                    text = if (showManualEntry) "Hide manual entry" else "Paste pairing JSON manually",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 14.sp
                )
            }

            if (showManualEntry) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = manualTokenText,
                        onValueChange = { manualTokenText = it },
                        placeholder = {
                            Text(
                                text = "Paste payload JSON from terminal",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            focusedTextColor = MaterialTheme.colorScheme.onSurface,
                            unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                    Button(
                        onClick = {
                            val parsed = QrPayload.parse(manualTokenText.trim())
                            parsed.onSuccess { payload ->
                                if (payload.isExpired) {
                                    scanError = "QR code has expired. Run 'mconnect pair' again."
                                } else {
                                    scanError = null
                                    scannedPayload = payload
                                    onPairSuccess(payload)
                                }
                            }.onFailure {
                                scanError = "Failed to parse JSON"
                            }
                        },
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text(
                            text = "Submit pairing",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun CameraPreview(
    isScanning: Boolean = true,
    onQrDetected: (String) -> Unit
) {
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current

    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    val currentIsScanning by rememberUpdatedState(isScanning)
    val currentOnQrDetected by rememberUpdatedState(onQrDetected)
    val isThrottled = remember { java.util.concurrent.atomic.AtomicBoolean(false) }

    LaunchedEffect(isScanning) {
        if (isScanning) {
            isThrottled.set(false)
        }
    }

    DisposableEffect(lifecycleOwner) {
        onDispose {
            try {
                cameraProvider?.unbindAll()
            } catch (e: Exception) {
                e.printStackTrace()
            }
            cameraExecutor.shutdown()
        }
    }

    AndroidView(
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)

            cameraProviderFuture.addListener({
                val provider = cameraProviderFuture.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val imageAnalysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1280, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                val reader = MultiFormatReader().apply {
                    val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
                    setHints(hints)
                }

                imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                    if (currentIsScanning && !isThrottled.get()) {
                        val text = scanBarcode(imageProxy, reader)
                        if (text != null && currentIsScanning && isThrottled.compareAndSet(false, true)) {
                            previewView.post { currentOnQrDetected(text) }
                        }
                    }
                    imageProxy.close()
                }

                val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
                try {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageAnalysis)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }, ContextCompat.getMainExecutor(ctx))

            previewView
        },
        modifier = Modifier.fillMaxSize()
    )
}

private fun scanBarcode(imageProxy: ImageProxy, reader: MultiFormatReader): String? {
    val plane = imageProxy.planes[0]
    val buffer: ByteBuffer = plane.buffer
    val data = ByteArray(buffer.remaining())
    buffer.get(data)

    val width = imageProxy.width
    val height = imageProxy.height
    val source = PlanarYUVLuminanceSource(
        data, width, height, 0, 0, width, height, false
    )
    val binaryBitmap = BinaryBitmap(HybridBinarizer(source))

    return try {
        val result = reader.decodeWithState(binaryBitmap)
        result.text
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
}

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import dev.desx.connection.ConnectionStatus
import dev.desx.pairing.QrPayload
import dev.desx.ui.theme.*
import java.nio.ByteBuffer
import java.util.concurrent.Executors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingScreen(
    connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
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

    LaunchedEffect(connectionStatus) {
        if (connectionStatus == ConnectionStatus.AUTH_FAILED) {
            scanError = "Authentication failed: Pairing code expired or invalid."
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
            TopAppBar(
                title = { Text("Pair with Arch Laptop", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = DeckTextPrimary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DeckDarkBg)
            )
        },
        containerColor = DeckDarkBg
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Run 'deckd pair' in your terminal and point the camera at the QR code.",
                style = MaterialTheme.typography.bodyMedium,
                color = DeckTextSecondary
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Camera Viewfinder Box
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .border(2.dp, DeckAccent, RoundedCornerShape(16.dp))
                    .background(Color.Black, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (hasCameraPermission) {
                    CameraPreview(
                        onQrDetected = { raw ->
                            if (scannedPayload != null) return@CameraPreview
                            val result = QrPayload.parse(raw)
                            result.onSuccess { payload ->
                                if (payload.isExpired) {
                                    scanError = "QR code has expired. Run 'deckd pair' again."
                                } else {
                                    scannedPayload = payload
                                    onPairSuccess(payload)
                                }
                            }.onFailure {
                                scanError = "Invalid MConnect QR format"
                            }
                        }
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null, tint = DeckTextSecondary, modifier = Modifier.size(48.dp))
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Camera permission required", color = DeckTextSecondary)
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                            colors = ButtonDefaults.buttonColors(containerColor = DeckAccent, contentColor = M3OnPrimary)
                        ) {
                            Text("Grant Permission")
                        }
                    }
                }
            }

            scanError?.let { err ->
                Spacer(modifier = Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = DeckDanger)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(err, color = DeckDanger, style = MaterialTheme.typography.bodyMedium)
                }
            }

            scannedPayload?.let { payload ->
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = DeckAccent,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Connecting to ${payload.deviceName}...", color = DeckAccent, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.width(12.dp))
                    TextButton(onClick = {
                        scannedPayload = null
                        onCancelPairing()
                    }) {
                        Text("Cancel", color = DeckDanger)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Manual JSON entry button for emulators or testing
            TextButton(onClick = { showManualEntry = !showManualEntry }) {
                Text(if (showManualEntry) "Hide Manual Entry" else "Or Paste Pairing JSON Manually", color = DeckAccent)
            }

            if (showManualEntry) {
                OutlinedTextField(
                    value = manualTokenText,
                    onValueChange = { manualTokenText = it },
                    placeholder = { Text("Paste payload JSON from terminal") },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DeckAccent,
                        unfocusedBorderColor = DeckBorder
                    )
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        val parsed = QrPayload.parse(manualTokenText.trim())
                        parsed.onSuccess { payload ->
                            scannedPayload = payload
                            onPairSuccess(payload)
                        }.onFailure {
                            scanError = "Failed to parse JSON"
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DeckAccent, contentColor = M3OnPrimary),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Submit Pairing")
                }
            }
        }
    }
}

@Composable
fun CameraPreview(onQrDetected: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current

    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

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

                var detected = false

                imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                    if (!detected) {
                        val text = scanBarcode(imageProxy, reader)
                        if (text != null) {
                            detected = true
                            previewView.post { onQrDetected(text) }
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

package dev.marketvision.app

import android.content.Context
import android.net.Uri
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private fun retailScanner() = BarcodeScanning.getClient(
    BarcodeScannerOptions.Builder().setBarcodeFormats(
        Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_ITF,
    ).build(),
)

private fun uniqueRetailCode(results: List<Barcode>): String? =
    results.mapNotNull { it.rawValue?.takeIf(::retailBarcode) }
        .distinctBy { it.padStart(14, '0') }.singleOrNull()

suspend fun scanImage(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    val scanner = retailScanner()
    try {
        val image = InputImage.fromFilePath(context, uri)
        uniqueRetailCode(Tasks.await(scanner.process(image), 12, TimeUnit.SECONDS))
    } catch (_: Exception) {
        null
    } finally {
        scanner.close()
    }
}

@Composable
fun BarcodeCamera(onCode: (String) -> Unit, onError: () -> Unit) {
    var delivered by remember { mutableStateOf(false) }
    BarcodePreview(onError = onError) { detections ->
        if (!delivered) detections.distinctBy { it.key }.singleOrNull()?.let {
            delivered = true
            onCode(it.code)
        }
    }
}

@Composable
internal fun BarcodePreview(onError: () -> Unit, onFrame: (List<BarcodeAnchor>) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val latestFrame by rememberUpdatedState(onFrame)
    val latestError by rememberUpdatedState(onError)
    val preview = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            clipToOutline = true
        }
    }

    AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
    DisposableEffect(owner, preview) {
        val main = ContextCompat.getMainExecutor(context)
        val scanner = retailScanner()
        val controller = LifecycleCameraController(context)
        var closed = false
        try {
            controller.cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
            controller.setImageAnalysisBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            controller.setImageAnalysisAnalyzer(
                main,
                MlKitAnalyzer(listOf(scanner), ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED, main) { result ->
                    if (!closed && preview.width > 0 && preview.height > 0) {
                        val detections = result.getValue(scanner).orEmpty().mapNotNull { code ->
                            val value = code.rawValue?.takeIf(::retailBarcode) ?: return@mapNotNull null
                            val box = code.boundingBox ?: return@mapNotNull null
                            // CameraX maps these pixels to PreviewView after rotation and cropping.
                            if (box.exactCenterX() !in 0f..preview.width.toFloat() ||
                                box.exactCenterY() !in 0f..preview.height.toFloat()
                            ) return@mapNotNull null
                            val bounds = AnchorBounds(
                                box.left.toFloat().div(preview.width).coerceIn(0f, 1f),
                                box.top.toFloat().div(preview.height).coerceIn(0f, 1f),
                                box.right.toFloat().div(preview.width).coerceIn(0f, 1f),
                                box.bottom.toFloat().div(preview.height).coerceIn(0f, 1f),
                            )
                            BarcodeAnchor(value, bounds).takeIf { bounds.area > 0f }
                        }
                        latestFrame(detections)
                    }
                },
            )
            preview.controller = controller
            controller.bindToLifecycle(owner)
            val initialized = controller.initializationFuture
            initialized.addListener({
                if (!closed) {
                    try {
                        initialized.get()
                        if (!controller.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) latestError()
                    } catch (_: Exception) {
                        latestError()
                    }
                }
            }, main)
        } catch (_: Exception) {
            main.execute { if (!closed) latestError() }
        }
        onDispose {
            closed = true
            controller.clearImageAnalysisAnalyzer()
            preview.controller = null
            controller.unbind()
            scanner.close()
        }
    }
}

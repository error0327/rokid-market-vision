package dev.marketvision.app

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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

@OptIn(ExperimentalGetImage::class)
@Composable
fun BarcodeCamera(onCode: (String) -> Unit, onError: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val latestCode by rememberUpdatedState(onCode)
    val latestError by rememberUpdatedState(onError)
    val previewView = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            clipToOutline = true
        }
    }
    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
    DisposableEffect(owner, previewView) {
        val main = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        val scanner = retailScanner()
        val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        var provider: ProcessCameraProvider? = null
        var closed = false
        var delivered = false
        analysis.setAnalyzer(main) { proxy ->
            val image = proxy.image
            if (closed || delivered || image == null) {
                proxy.close()
            } else {
                scanner.process(InputImage.fromMediaImage(image, proxy.imageInfo.rotationDegrees))
                    .addOnCompleteListener(main) { task ->
                        proxy.close()
                        if (!closed && !delivered && task.isSuccessful) {
                            uniqueRetailCode(task.result)?.let {
                                delivered = true
                                latestCode(it)
                            }
                        }
                    }
            }
        }
        future.addListener({
            if (!closed) {
                try {
                    provider = future.get()
                    provider?.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (_: Exception) {
                    latestError()
                }
            }
        }, main)
        onDispose {
            closed = true
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            scanner.close()
        }
    }
}

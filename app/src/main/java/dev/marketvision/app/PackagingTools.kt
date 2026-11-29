package dev.marketvision.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@Composable
internal fun PackagingTools(language: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = remember { MarketApi(BuildConfig.API_URL) }
    val cloudAvailable = Build.VERSION.SDK_INT >= 28 && BuildConfig.API_URL.startsWith("https://")
    var source by remember { mutableStateOf<Uri?>(null) }
    var local by remember { mutableStateOf<String?>(null) }
    var cloud by remember { mutableStateOf<Pair<String, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var cloudError by remember { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }
    var access by remember { mutableStateOf("") }

    fun close() {
        source = null
        local = null
        cloud = null
        consent = false
        cloudError = false
        access = ""
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { selected ->
        if (selected != null) {
            close()
            source = selected
            busy = true
            scope.launch {
                try {
                    local = withContext(Dispatchers.IO) { labelText(context, selected) }.orEmpty()
                } finally {
                    busy = false
                }
            }
        }
    }
    TextButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
        Text(stringResource(R.string.packaging_read))
    }
    val photo = source ?: return
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.packaging_read)) },
        text = {
            Column(Modifier.heightIn(max = 415.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                cloud?.let { (provider, report) ->
                    Text(stringResource(R.string.packaging_ai_source, provider), color = Laser)
                    Text(report)
                }
                if (busy) Text(stringResource(R.string.basket_calculating))
                if (cloudError) Text(stringResource(R.string.packaging_cloud_error), color = Soft)
                local?.let { text ->
                    Text(stringResource(R.string.packaging_local), color = Soft)
                    Text(text.ifBlank { stringResource(R.string.packaging_no_text) })
                }
                if (cloudAvailable && cloud == null && !busy) {
                    Text(stringResource(R.string.packaging_consent))
                    Checkbox(checked = consent, onCheckedChange = { consent = it })
                    if (consent) OutlinedTextField(
                        value = access, onValueChange = { access = it.take(128) }, singleLine = true,
                        label = { Text(stringResource(R.string.packaging_access)) },
                        visualTransformation = PasswordVisualTransformation(),
                    )
                }
            }
        },
        confirmButton = {
            if (cloudAvailable && cloud == null) {
                TextButton(enabled = !busy && consent && access.trim().length >= 32, onClick = {
                    if (Build.VERSION.SDK_INT >= 28) {
                        val credential = access.trim()
                        access = ""
                        cloudError = false
                        busy = true
                        scope.launch {
                            try {
                                cloud = withContext(Dispatchers.IO) {
                                    api.analyzeLabel(jpeg(context, photo), language, credential)
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                cloudError = true
                            } finally {
                                busy = false
                            }
                        }
                    }
                }) { Text(stringResource(R.string.packaging_analyze)) }
            }
        },
        dismissButton = {
            TextButton(onClick = ::close, enabled = !busy) { Text(stringResource(android.R.string.ok)) }
        },
    )
}

private fun labelText(context: Context, uri: Uri): String? {
    val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    return try {
        Tasks.await(recognizer.process(InputImage.fromFilePath(context, uri)), 15, TimeUnit.SECONDS)
            .text.take(6000)
    } catch (_: Exception) {
        null
    } finally {
        recognizer.close()
    }
}

@RequiresApi(28)
private fun jpeg(context: Context, uri: Uri): String {
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val dimensions = info.size
        val scale = (1600.0 / maxOf(dimensions.width, dimensions.height)).coerceAtMost(1.0)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize((dimensions.width * scale).roundToInt().coerceAtLeast(1),
            (dimensions.height * scale).roundToInt().coerceAtLeast(1))
    }
    return try {
        val bytes = ByteArrayOutputStream()
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 82, bytes))
        require(bytes.size() <= 990_000)
        Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    } finally {
        bitmap.recycle()
    }
}

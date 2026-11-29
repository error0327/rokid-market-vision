package dev.marketvision.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

internal val Laser = Color(0xFF82FFA8)
internal val Soft = Color(0xFFA1BCAB)
internal val Ink = Color(0xFF070F0B)
internal val Panel = Color(0xFF0C1B12)
internal val Line = Color(0xFF294E37)

private val colors = darkColorScheme(
    primary = Laser, onPrimary = Color(0xFF092313), secondary = Soft,
    background = Ink, surface = Panel, onSurface = Color(0xFFE5F8EB),
    onBackground = Color(0xFFE5F8EB), outline = Line, onSurfaceVariant = Soft,
)

class MainActivity : ComponentActivity() {
    private val rokidInstaller by viewModels<RokidInstaller>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clearBar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = clearBar, navigationBarStyle = clearBar)
        setContent {
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize(), color = Ink, contentColor = colors.onBackground) {
                    MarketScreen(this, if (Build.VERSION.SDK_INT >= 31) rokidInstaller else null)
                }
            }
        }
    }

    @Deprecated("Rokid CXR-L chooses the authorization request code")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ROKID_AUTH_REQUEST && Build.VERSION.SDK_INT >= 31) {
            rokidInstaller.authorized(resultCode, data)
        }
    }
}

private enum class Page(val label: Int) {
    Prices(R.string.prices), Product(R.string.product), Compare(R.string.compare)
}

private enum class CaptureMode { Single, Live }

@Composable
private fun MarketScreen(activity: MainActivity, installer: RokidInstaller?, model: MarketViewModel = viewModel()) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.language.let { if (it == "iw") "he" else it }.takeIf { it in setOf("en", "he", "ar", "ru") } ?: "en"
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var input by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableStateOf(Page.Prices) }
    var capture by rememberSaveable { mutableStateOf<CaptureMode?>(null) }
    var pendingCapture by rememberSaveable { mutableStateOf(CaptureMode.Single) }
    var imageBusy by remember { mutableStateOf(false) }
    var cityMenu by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableIntStateOf(0) }

    fun submit(code: String) {
        if (!retailBarcode(code)) {
            error = R.string.invalid_barcode
            return
        }
        focus.clearFocus()
        input = code
        error = 0
        capture = null
        page = Page.Prices
        model.lookup(code, language)
    }

    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) capture = pendingCapture else error = R.string.camera_denied
    }

    fun openCamera(mode: CaptureMode) {
        focus.clearFocus()
        error = 0
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            capture = mode
        } else {
            pendingCapture = mode
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            imageBusy = true
            error = 0
            scope.launch {
                val code = scanImage(context.applicationContext, uri)
                imageBusy = false
                if (code != null) submit(code) else error = R.string.image_no_code
            }
        }
    }
    BackHandler(capture != null) { capture = null }
    LaunchedEffect(model) { model.loadCities() }

    val selected = model.result
    val busy = model.busy || imageBusy
    val scroll = rememberScrollState()
    LaunchedEffect(page, selected?.code) { scroll.scrollTo(0) }
    Box(Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
        Column(
            modifier = Modifier.align(Alignment.TopCenter).widthIn(max = 600.dp)
                .fillMaxWidth().verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, color = Laser)
                    Text(stringResource(R.string.market_label), color = Soft, style = MaterialTheme.typography.labelMedium)
                }
                Box {
                    TextButton(onClick = { cityMenu = true }, enabled = !busy && capture == null) {
                        Text(model.city.ifEmpty { stringResource(R.string.all_areas) })
                    }
                    DropdownMenu(expanded = cityMenu, onDismissRequest = { cityMenu = false }) {
                        (listOf("") + model.cities).forEach { city ->
                            DropdownMenuItem(text = { Text(city.ifEmpty { stringResource(R.string.all_areas) }) },
                                onClick = { cityMenu = false; model.changeCity(city, language) })
                        }
                    }
                }
            }

            if (capture != null) {
                val live = capture == CaptureMode.Live
                if (live) HudLabel(stringResource(R.string.live_simulator))
                Box(Modifier.fillMaxWidth().aspectRatio(if (live) 480f / 398f else 1.2f)
                    .clip(RoundedCornerShape(16.dp)).background(Panel)) {
                    val onCameraError = {
                        capture = null
                        error = R.string.camera_error
                    }
                    if (live) {
                        LiveProductHud(
                            lookup = { model.lookupForHud(it, language) },
                            onSelect = ::submit,
                            onError = onCameraError,
                        )
                    } else {
                        BarcodeCamera(onCode = ::submit, onError = onCameraError)
                        Reticle(Modifier.align(Alignment.Center).fillMaxWidth(.65f).height(100.dp))
                    }
                }
                if (live) Text(stringResource(R.string.live_aim), color = Soft)
                TextButton(onClick = { capture = null }) { Text(stringResource(R.string.close_camera)) }
            } else {
                Hud(
                    item = if (page == Page.Compare) null else selected,
                    compared = model.pinned,
                    isComparison = page == Page.Compare,
                    isProduct = page == Page.Product,
                    busy = busy,
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                GlassesSetup(model.city, language, activity, installer)
                BasketPanel(selected.takeUnless { busy }, model.city)
                PackagingTools(language)
                Button(modifier = Modifier.fillMaxWidth(), enabled = !busy,
                    onClick = { openCamera(CaptureMode.Live) }) { Text(stringResource(R.string.live_hud)) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(modifier = Modifier.weight(1f), enabled = !busy,
                        onClick = { openCamera(CaptureMode.Single) }) { Text(stringResource(R.string.scan_camera)) }
                    TextButton(modifier = Modifier.weight(1f), enabled = !busy, onClick = {
                        focus.clearFocus()
                        imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }) { Text(stringResource(R.string.scan_photo)) }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it.mapNotNull(Char::digitToIntOrNull).take(14).joinToString(""); error = 0 },
                        modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.barcode)) },
                        singleLine = true, isError = error == R.string.invalid_barcode,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr,
                        ),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { if (!busy) submit(input) }),
                    )
                    TextButton(onClick = { submit(input) }, enabled = !busy && input.isNotEmpty()) {
                        Text(stringResource(R.string.lookup))
                    }
                }
                if (error != 0) Text(stringResource(error), color = MaterialTheme.colorScheme.error)

                if (selected != null || model.pinned.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().border(1.dp, Line, RoundedCornerShape(12.dp)),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        Page.entries.forEach { target ->
                            TextButton(
                                onClick = { page = target },
                                modifier = Modifier.weight(1f).background(
                                    if (page == target) Line.copy(alpha = .45f) else Color.Transparent,
                                    RoundedCornerShape(11.dp),
                                ),
                            ) { Text(stringResource(target.label), color = if (page == target) Laser else Soft) }
                        }
                    }
                    if (page == Page.Compare) {
                        CompareDetails(model.pinned, preferenceTerms(model.preferencesText), onRemove = model::togglePin)
                    } else if (selected != null && !busy) {
                        val pinned = model.pinned.any { it.code.padStart(14, '0') == selected.code.padStart(14, '0') }
                        if (selected.name != null) {
                            TextButton(onClick = { model.togglePin(selected) }, enabled = pinned || model.pinned.size < 4) {
                                Text(stringResource(if (pinned) R.string.remove_compare else R.string.add_compare))
                            }
                        }
                        when (page) {
                            Page.Prices -> {
                                PriceDetails(selected.market, model.city)
                                NearbyPrices(selected.code)
                                WatchPrice(selected, model.city)
                                PriceHistory(selected.code, model.city)
                            }
                            Page.Product -> {
                                IngredientPreferences(model.preferencesText, model::saveIngredients)
                                ProductDetails(selected, preferenceTerms(model.preferencesText))
                            }
                            Page.Compare -> Unit
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

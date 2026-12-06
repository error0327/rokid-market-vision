package dev.marketvision.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun GlassesSetup(
    modifier: Modifier, city: String, language: String, activity: Activity, installer: RokidInstaller?,
    connection: Connection, paired: Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("glasses_session", Context.MODE_PRIVATE) }
    val api = remember { MarketApi(BuildConfig.API_URL) }
    val installation = if (Build.VERSION.SDK_INT >= 31) installer?.state?.collectAsState()?.value else null
    val bundled = remember(activity) {
        runCatching { activity.assets.list("").orEmpty().contains(ROKID_APK_ASSET) }.getOrDefault(false)
    }
    var enteringCode by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf(0) }
    var note by rememberSaveable { mutableStateOf(0) }
    var submitting by remember { mutableStateOf(false) }

    fun startHotspot() {
        note = 0
        runCatching { GlassesHotspotService.start(context, city, language) }
            .onFailure { note = R.string.glasses_hotspot_failed }
    }
    val nearby = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) startHotspot() else note = R.string.glasses_hotspot_permission
    }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) startHotspot()
        else note = R.string.glasses_hotspot_permission
    }
    fun requestQr() {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
            else Manifest.permission.ACCESS_FINE_LOCATION
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) startHotspot()
        else if (Build.VERSION.SDK_INT >= 31 && Build.VERSION.SDK_INT < 33) {
            location.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        } else nearby.launch(permission)
    }

    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 17.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(painterResource(R.drawable.companion_brand), null, Modifier.size(32.dp), tint = Pine)
            Text(stringResource(R.string.app_name), color = Pine, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }
        Text(stringResource(R.string.glasses_setup), fontSize = 35.sp, lineHeight = 41.sp, fontWeight = FontWeight.Black)
        ConnectionCard(connection, showPhoto = true)
        Text(stringResource(if (paired || connection.lastSeen > 0) R.string.companion_reconnect
            else R.string.companion_pair), Modifier.padding(top = 5.dp), fontSize = 24.sp,
            lineHeight = 29.sp, fontWeight = FontWeight.Bold)
        val actionsEnabled = !connection.running && installation?.busy != true
        val shape = RoundedCornerShape(13.dp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = ::requestQr, enabled = actionsEnabled,
                modifier = Modifier.weight(1f).heightIn(min = 64.dp), shape = shape,
                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 12.dp)) {
                PairingAction(R.drawable.companion_qr, R.string.glasses_hotspot_show)
            }
            OutlinedButton(onClick = {
                code = ""
                error = 0
                note = 0
                enteringCode = true
            }, enabled = actionsEnabled, modifier = Modifier.weight(1f).heightIn(min = 64.dp), shape = shape,
                border = BorderStroke(1.5.dp, if (actionsEnabled) Pine else CompanionLine),
                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 12.dp)) {
                PairingAction(R.drawable.companion_code, R.string.glasses_manual_pair)
            }
        }
        if (note != 0) Text(stringResource(note), color = CompanionMuted)
        (connection.hotspot as? GlassesHotspotService.State.Failed)?.let {
            Text(stringResource(it.message), color = CompanionMuted)
        }
        Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            HorizontalDivider(color = CompanionLine)
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(
                enabled = installer != null && bundled && actionsEnabled,
                onClick = {
                    if (Build.VERSION.SDK_INT >= 31) installer?.begin(activity, RokidInstaller.Action.INSTALL)
                },
            ).padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                Icon(painterResource(R.drawable.companion_download), null, Modifier.size(27.dp))
                Text(stringResource(R.string.companion_install), Modifier.weight(1f),
                    fontWeight = FontWeight.Bold, fontSize = 19.sp)
                Text(forwardChevron(), fontSize = 28.sp)
            }
            HorizontalDivider(color = CompanionLine)
        }
        if (installer == null) Text(stringResource(R.string.rokid_install_phone_version), color = CompanionMuted)
        else if (!bundled) Text(stringResource(R.string.rokid_install_missing_apk), color = CompanionMuted)
        if (installation != null && installation.message != 0) {
            Text(stringResource(installation.message), color = CompanionMuted)
        }
        if (installation?.reauthorize == true) {
            TextButton(enabled = actionsEnabled, onClick = {
                if (Build.VERSION.SDK_INT >= 31) installer?.authorizeAgain(activity)
            }) { Text(stringResource(R.string.rokid_install_authorize_again)) }
        }
    }

    val scan = connection.hotspot as? GlassesHotspotService.State.Scan
    if (scan != null) {
        AlertDialog(
            onDismissRequest = { GlassesHotspotService.stop(context) },
            modifier = Modifier.fillMaxWidth(.95f).widthIn(max = 500.dp),
            properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(stringResource(R.string.glasses_hotspot_show)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PairingQr(scan.offer.encode())
                    Text(stringResource(R.string.glasses_hotspot_scan), color = CompanionMuted)
                }
            },
            confirmButton = {
                TextButton(onClick = { GlassesHotspotService.stop(context) }) {
                    Text(stringResource(R.string.glasses_hotspot_stop))
                }
            },
        )
    }

    if (enteringCode && !connection.running) {
        AlertDialog(
            onDismissRequest = { if (!submitting) enteringCode = false },
            title = { Text(stringResource(R.string.glasses_manual_pair)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.glasses_manual_instructions))
                    OutlinedTextField(
                        value = code,
                        onValueChange = { value -> code = value.uppercase(Locale.ROOT).filter {
                            it in "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
                        }.take(10) },
                        label = { Text(stringResource(R.string.glasses_code)) },
                        enabled = !submitting, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(textDirection = TextDirection.Ltr),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    )
                    if (error != 0) Text(stringResource(error), color = CompanionMuted)
                }
            },
            confirmButton = {
                Button(enabled = !submitting && code.length == 10, onClick = {
                    submitting = true
                    error = 0
                    scope.launch {
                        try {
                            val previous = prefs.getString("token", null)
                            val token = withContext(Dispatchers.IO) { api.claimGlasses(code, city, language, previous) }
                            prefs.edit().putString("token", token).apply()
                            enteringCode = false
                            note = R.string.glasses_paired
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (fault: MarketHttpError) {
                            error = if (fault.status in listOf(404, 422)) R.string.glasses_bad_code else R.string.glasses_error
                        } catch (_: Exception) {
                            error = R.string.glasses_error
                        } finally {
                            submitting = false
                        }
                    }
                }) { Text(stringResource(R.string.companion_pair)) }
            },
            dismissButton = {
                TextButton(enabled = !submitting, onClick = { enteringCode = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun PairingAction(icon: Int, label: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(icon), null, Modifier.size(21.dp))
        Text(stringResource(label), fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun PairingQr(payload: String) {
    val view = LocalView.current
    val window = ((view as? DialogWindowProvider) ?: (view.parent as? DialogWindowProvider))?.window
    DisposableEffect(window) {
        val brightness = window?.attributes?.screenBrightness
        val wasKeptOn = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        if (window != null) {
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            if (window != null && brightness != null) {
                window.attributes = window.attributes.apply { screenBrightness = brightness }
                if (!wasKeptOn) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
    val qr = remember(payload) { QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 0, 0) }
    val description = stringResource(R.string.glasses_hotspot_qr)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth(.96f).aspectRatio(1f).semantics { contentDescription = description }) {
            drawRect(Color.White)
            val module = (size.width / qr.width).toInt().coerceAtLeast(1).toFloat()
            val inset = ((size.width - module * qr.width) / 2).toInt().toFloat()
            for (row in 0 until qr.height) {
                for (column in 0 until qr.width) {
                    if (qr[column, row]) drawRect(Color.Black, Offset(inset + column * module, inset + row * module),
                        Size(module, module))
                }
            }
        }
    }
}

package dev.marketvision.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.round

private const val RADIUS = 5

@Composable
internal fun NearbyPrices(code: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = remember { MarketApi(BuildConfig.API_URL) }
    var open by remember(code) { mutableStateOf(false) }
    var loading by remember(code) { mutableStateOf(false) }
    var error by remember(code) { mutableStateOf<Int?>(null) }
    var result by remember(code) { mutableStateOf<PriceResult?>(null) }

    fun lookup() {
        loading = true
        result = null
        error = null
        scope.launch {
            try {
                val location = withTimeoutOrNull(10_000) { coarseLocation(context) }
                if (location == null) error = R.string.nearby_location
                else result = withContext(Dispatchers.IO) {
                    api.nearby(code, approximate(location.latitude), approximate(location.longitude), RADIUS)
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (_: Exception) {
                error = R.string.nearby_data_missing
            } finally {
                loading = false
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) lookup() else error = R.string.nearby_location
    }

    TextButton(onClick = { open = true }) { Text(stringResource(R.string.nearby_button)) }
    if (!open) return
    AlertDialog(
        onDismissRequest = { if (!loading) open = false },
        title = { Text(stringResource(R.string.nearby_button)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.nearby_explanation, RADIUS), color = Soft)
                if (loading) Text(stringResource(R.string.basket_calculating))
                error?.let { Text(stringResource(it), color = Soft) }
                result?.let { PriceDetails(it, "", stringResource(R.string.nearby_scope, RADIUS)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !loading, onClick = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED) lookup()
                else permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            }) { Text(stringResource(R.string.nearby_action)) }
        },
        dismissButton = {
            TextButton(enabled = !loading, onClick = { open = false }) { Text(stringResource(android.R.string.ok)) }
        },
    )
}

@SuppressLint("MissingPermission")
private suspend fun coarseLocation(context: Context): Location? {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        != PackageManager.PERMISSION_GRANTED) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val enabled = manager.getProviders(true)
    val provider = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        .firstOrNull { it in enabled } ?: return null
    return suspendCancellableCoroutine { waiting ->
        val cancellation = CancellationSignal()
        waiting.invokeOnCancellation { cancellation.cancel() }
        LocationManagerCompat.getCurrentLocation(manager, provider, cancellation,
            ContextCompat.getMainExecutor(context)) { location -> if (waiting.isActive) waiting.resume(location) }
    }
}

private fun approximate(degree: Double) = round(degree * 1_000) / 1_000

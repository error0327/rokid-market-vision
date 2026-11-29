package dev.marketvision.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun GlassesSetup(city: String, language: String) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("glasses_session", Context.MODE_PRIVATE) }
    val api = remember { MarketApi(BuildConfig.API_URL) }
    val scope = rememberCoroutineScope()
    var token by remember(prefs) { mutableStateOf(prefs.getString("token", null)) }
    var opened by rememberSaveable { mutableStateOf(false) }
    var enteringCode by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableIntStateOf(0) }

    fun save(value: String?) {
        prefs.edit().putString("token", value).apply()
        token = value
    }

    fun submit(success: Int, staleToken: Boolean = false, action: suspend () -> Unit) {
        busy = true
        message = 0
        scope.launch {
            try {
                action()
                message = success
            } catch (error: CancellationException) {
                throw error
            } catch (error: MarketHttpError) {
                message = when (error.status) {
                    401 -> {
                        if (staleToken) save(null)
                        R.string.glasses_expired
                    }
                    404, 422 -> R.string.glasses_bad_code
                    else -> R.string.glasses_error
                }
            } catch (_: Exception) {
                message = R.string.glasses_error
            } finally {
                busy = false
            }
        }
    }

    TextButton(onClick = {
        enteringCode = token == null
        code = ""
        message = 0
        opened = true
    }) { Text(stringResource(R.string.glasses_setup)) }
    if (!opened) return

    AlertDialog(
        onDismissRequest = { if (!busy) opened = false },
        title = { Text(stringResource(R.string.glasses_setup)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (enteringCode || token == null) {
                    Text(stringResource(R.string.glasses_instructions))
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.uppercase(Locale.ROOT).filter { character ->
                            character in "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
                        }.take(10) },
                        label = { Text(stringResource(R.string.glasses_code)) },
                        enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(textDirection = TextDirection.Ltr),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    )
                } else {
                    TextButton(enabled = !busy, onClick = { enteringCode = true; code = ""; message = 0 }) {
                        Text(stringResource(R.string.glasses_pair_new))
                    }
                    TextButton(enabled = !busy, onClick = {
                        val current = token ?: return@TextButton
                        submit(R.string.glasses_unpaired, staleToken = true) {
                            withContext(Dispatchers.IO) { api.disconnectGlasses(current) }
                            save(null)
                            enteringCode = true
                            code = ""
                        }
                    }) { Text(stringResource(R.string.glasses_disconnect)) }
                }
                if (message != 0) Text(stringResource(message))
            }
        },
        confirmButton = {
            val pair = enteringCode || token == null
            TextButton(enabled = !busy && (!pair || code.length == 10), onClick = {
                val current = token
                if (pair) {
                    submit(R.string.glasses_paired) {
                        save(withContext(Dispatchers.IO) { api.claimGlasses(code, city, language, current) })
                        enteringCode = false
                        code = ""
                    }
                } else if (current != null) {
                    submit(R.string.glasses_updated, staleToken = true) {
                        withContext(Dispatchers.IO) { api.updateGlasses(current, city, language) }
                    }
                }
            }) { Text(stringResource(if (pair) R.string.glasses_pair else R.string.glasses_apply_area)) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { opened = false }) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

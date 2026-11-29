package dev.marketvision.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import java.text.Normalizer
import java.util.Locale

@Composable
internal fun IngredientPreferences(value: String, save: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    TextButton(onClick = { input = value; open = true }) {
        Text(stringResource(R.string.ingredient_preferences))
    }
    if (!open) return
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.ingredient_preferences)) },
        text = {
            OutlinedTextField(value = input, onValueChange = { input = it.take(300) },
                label = { Text(stringResource(R.string.ingredient_preference_hint)) })
        },
        confirmButton = {
            TextButton(onClick = { save(input); open = false }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

internal fun preferenceTerms(raw: String): List<String> =
    raw.split(',', '،', '\n').map(String::trim).filter { normalized(it).length >= 2 }.distinct().take(20)

internal fun preferenceMatches(facts: Product?, terms: List<String>): List<String>? {
    val descriptions = facts?.let { item ->
        val declarations = (item.allergens + item.traces).map { it.substringAfter(':') }
        (listOfNotNull(item.ingredients) + declarations).map { " ${normalized(it)} " }
    }.orEmpty()
    val matches = terms.filter { term -> descriptions.any { " ${normalized(term)} " in it } }
    if (matches.isEmpty() && facts?.ingredients.isNullOrBlank()) return null
    return matches
}

private fun normalized(value: String): String = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
    .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

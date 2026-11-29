package dev.marketvision.app

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

@Composable
internal fun BasketPanel(selected: Result?, city: String) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("shopping_basket", Context.MODE_PRIVATE) }
    val api = remember { MarketApi(BuildConfig.API_URL) }
    var items by remember(prefs) { mutableStateOf(readItems(prefs.getString("items", "[]").orEmpty())) }
    var open by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var quotes by remember { mutableStateOf<List<BasketQuote>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val maps = LocalUriHandler.current

    fun save(updated: List<ShoppingItem>) {
        val json = JSONArray()
        updated.forEach { json.put(JSONObject().put("code", it.code).put("name", it.name).put("quantity", it.quantity)) }
        prefs.edit().putString("items", json.toString()).apply()
        items = updated
        quotes = null
        failed = false
        refresh = 0
    }

    fun change(item: ShoppingItem, quantity: Int) {
        save(items.mapNotNull { row ->
            if (row.code == item.code) row.copy(quantity = quantity).takeIf { quantity > 0 } else row
        })
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { open = true }) {
            Text(stringResource(R.string.basket_count, items.sumOf(ShoppingItem::quantity)))
        }
        val barcode = selected?.code?.padStart(14, '0')
        if (barcode != null) {
            val current = items.firstOrNull { it.code == barcode }
            TextButton(enabled = if (current != null) current.quantity < 99 else items.size < 25, onClick = {
                if (current != null) change(current, current.quantity + 1)
                else save(items + ShoppingItem(barcode, selected?.name, 1))
            }) { Text(stringResource(R.string.basket_add)) }
        }
    }
    if (!open) return

    LaunchedEffect(items, city, refresh) {
        quotes = null
        failed = false
        loading = false
        if (refresh == 0 || items.isEmpty()) return@LaunchedEffect
        loading = true
        try {
            quotes = withContext(Dispatchers.IO) { api.quote(items, city) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    AlertDialog(
        onDismissRequest = { open = false; refresh = 0 },
        title = { Text(stringResource(R.string.basket_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (items.isEmpty()) Text(stringResource(R.string.basket_empty))
                items.forEach { item ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(item.name ?: item.code, Modifier.weight(1f))
                        TextButton(onClick = { change(item, item.quantity - 1) }) { Text("−") }
                        Text(item.quantity.toString())
                        TextButton(onClick = { change(item, item.quantity + 1) }, enabled = item.quantity < 99) { Text("+") }
                    }
                }
                if (loading) Text(stringResource(R.string.basket_calculating))
                if (failed) Text(stringResource(R.string.prices_unavailable))
                if (quotes?.isEmpty() == true) Text(stringResource(R.string.basket_no_quotes))
                val complete = quotes?.filter { it.missing.isEmpty() }.orEmpty()
                val saving = if (complete.size < 2) null else complete.last().total - complete.first().total
                if (saving != null && saving.signum() > 0) {
                    Text(stringResource(R.string.basket_savings, ils(saving)), color = Laser)
                }
                quotes?.forEach { quote ->
                    Text(listOfNotNull(quote.chain, quote.branch, quote.city).joinToString(" · "),
                        style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(if (quote.missing.isEmpty()) R.string.basket_total else R.string.basket_partial,
                        ils(quote.total)), color = Laser)
                    if (quote.missing.isNotEmpty()) {
                        val names = quote.missing.map { code -> items.find { it.code == code }?.name ?: code }
                        Text(stringResource(R.string.basket_missing, names.joinToString(", ")), color = Soft)
                    }
                    Text(stringResource(R.string.published_at, israelTime(quote.publishedAt)), color = Soft)
                    TextButton(onClick = {
                        if (quote.sourceUrl.startsWith("https://")) runCatching { maps.openUri(quote.sourceUrl) }
                    }) { Text(stringResource(R.string.source, quote.chain)) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { refresh += 1 }, enabled = !loading && items.isNotEmpty()) {
                Text(stringResource(R.string.basket_quote))
            }
        },
        dismissButton = {
            TextButton(onClick = { open = false; refresh = 0 }) { Text(stringResource(android.R.string.ok)) }
        },
    )
}

@Composable
internal fun PriceHistory(code: String, city: String) {
    val api = remember { MarketApi(BuildConfig.API_URL) }
    var opened by rememberSaveable(code, city) { mutableStateOf(false) }
    var points by remember(code, city) { mutableStateOf<List<PricePoint>?>(null) }
    var failed by remember(code, city) { mutableStateOf(false) }
    TextButton(onClick = { opened = !opened }) {
        Text(stringResource(R.string.price_history))
    }
    if (!opened) return
    LaunchedEffect(code, city) {
        failed = false
        try {
            points = withContext(Dispatchers.IO) { api.history(code, city) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        }
    }
    val history = points
    when {
        failed -> Text(stringResource(R.string.prices_unavailable), color = Soft)
        history == null -> Text(stringResource(R.string.basket_calculating), color = Soft)
        history.isEmpty() -> Text(stringResource(R.string.history_empty), color = Soft)
        else -> {
            val groups = history.groupBy { it.branchId }.values.take(4)
            groups.forEach { branch ->
                val series = branch.distinctBy { it.time }.take(25).reversed()
                Text("${branch.first().chain} · ${branch.first().branch}", style = MaterialTheme.typography.titleSmall)
                if (series.size > 1) {
                    HistoryPlot(series)
                    Text("${israelTime(series.first().time, compact = true)}  –  ${israelTime(series.last().time, compact = true)}", color = Soft)
                }
                Text(stringResource(R.string.history_range, ils(series.minOf { it.price }),
                    ils(series.maxOf { it.price }), ils(series.last().price)), color = Soft)
            }
        }
    }
}

@Composable
private fun HistoryPlot(points: List<PricePoint>) {
    val values = remember(points) {
        points.mapNotNull { point ->
            runCatching { Instant.parse(point.time).toEpochMilli() to point.price.toFloat() }.getOrNull()
        }
    }
    if (values.size < 2) return
    val low = values.minOf { it.second }
    val spread = (values.maxOf { it.second } - low).coerceAtLeast(.01f)
    val duration = (values.last().first - values.first().first).coerceAtLeast(1)
    Canvas(Modifier.fillMaxWidth().height(62.dp)) {
        val graph = values.map { (time, price) ->
            Offset((time - values.first().first).toFloat() / duration * size.width,
                size.height * (.9f - .8f * (price - low) / spread))
        }
        graph.zipWithNext().forEach { (start, end) -> drawLine(Laser, start, end, 2.dp.toPx()) }
        graph.forEach { drawCircle(Laser, 2.dp.toPx(), it) }
    }
}

private fun readItems(raw: String): List<ShoppingItem> = runCatching {
    val rows = JSONArray(raw)
    List(rows.length().coerceAtMost(25)) { index ->
        val row = rows.getJSONObject(index)
        ShoppingItem(row.getString("code"), if (row.isNull("name")) null else row.getString("name"),
            row.getInt("quantity"))
    }.filter { retailBarcode(it.code) && it.quantity in 1..99 }
}.getOrDefault(emptyList())

package dev.marketvision.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

internal val Pine = Color(0xFF103D31)
internal val Paper = Color(0xFFF6F7F1)
internal val Sage = Color(0xFFE1ECE2)
internal val CompanionInk = Color(0xFF151915)
internal val CompanionMuted = Color(0xFF515B53)
internal val CompanionLine = Color(0xFFD5DDD3)
internal val CompanionColors = lightColorScheme(
    primary = Pine, onPrimary = Color.White, primaryContainer = Sage, onPrimaryContainer = Pine,
    secondaryContainer = Sage, onSecondaryContainer = Pine, background = Paper, surface = Paper,
    onBackground = CompanionInk, onSurface = CompanionInk, onSurfaceVariant = CompanionMuted,
    outline = Color(0xFF738074), outlineVariant = CompanionLine,
)

private enum class CompanionTab(val label: Int, val icon: Int) {
    Activity(R.string.companion_activity, R.drawable.companion_home),
    Rokid(R.string.companion_rokid, R.drawable.companion_glasses),
    Settings(R.string.companion_settings, R.drawable.companion_settings),
}

@Composable
internal fun CompanionScreen(activity: MainActivity, installer: RokidInstaller?, model: MarketViewModel = viewModel()) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val language = locale.language.let { if (it == "iw") "he" else it }
        .takeIf { it in setOf("en", "he", "ar", "ru") } ?: "en"
    val api = remember { MarketApi(BuildConfig.API_URL) }
    val prefs = remember { context.getSharedPreferences("glasses_session", Context.MODE_PRIVATE) }
    var token by remember { mutableStateOf(prefs.getString("token", null)) }
    val history = remember { RecognitionHistory.get(context) }
    val entries by history.entries.collectAsState()
    val lastSeen by history.lastSeen.collectAsState()
    val hotspot by GlassesHotspotService.state.collectAsState()
    var directConnected by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(CompanionTab.Activity) }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "token") token = prefs.getString("token", null)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val usingHotspot = hotspot != GlassesHotspotService.State.Off && hotspot !is GlassesHotspotService.State.Failed
    LaunchedEffect(activity, token, usingHotspot) {
        directConnected = false
        if (usingHotspot) return@LaunchedEffect
        val current = token ?: return@LaunchedEffect
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                while (true) {
                    try {
                        val remote = withContext(Dispatchers.IO) {
                            val response = api.glassesActivity(current)
                            history.merge(RecognitionEntry.readAll(response.optJSONArray("events") ?: JSONArray()))
                            response.optLong("last_seen", 0).also(history::seen)
                        }
                        directConnected = System.currentTimeMillis() - remote in 0L..30_000L
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        directConnected = false
                    }
                    delay(12_000)
                }
            } finally {
                directConnected = false
            }
        }
    }
    BackHandler(tab != CompanionTab.Activity) { tab = CompanionTab.Activity }
    val connection = Connection(hotspot, directConnected, lastSeen)
    Scaffold(
        containerColor = Paper,
        bottomBar = {
            NavigationBar(containerColor = Paper, tonalElevation = 0.dp) {
                CompanionTab.entries.forEach { page ->
                    NavigationBarItem(
                        selected = tab == page, onClick = { tab = page },
                        icon = { Icon(painterResource(page.icon), contentDescription = null) },
                        label = { Text(stringResource(page.label)) },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = Sage, selectedIconColor = Pine, selectedTextColor = Pine,
                            unselectedIconColor = CompanionMuted, unselectedTextColor = CompanionMuted,
                        ),
                    )
                }
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            val page = Modifier.widthIn(max = 620.dp).fillMaxWidth()
            when (tab) {
                CompanionTab.Activity -> ActivityPage(page, entries, connection) { tab = CompanionTab.Rokid }
                CompanionTab.Rokid -> GlassesSetup(page, model.city, language, activity, installer, connection, token != null)
                CompanionTab.Settings -> CompanionSettings(page, activity, model, locale, language, api, token, connection)
            }
        }
    }
}

internal data class Connection(
    val hotspot: GlassesHotspotService.State,
    val direct: Boolean,
    val lastSeen: Long,
) {
    val connected get() = hotspot is GlassesHotspotService.State.Connected || direct
    val running get() = hotspot is GlassesHotspotService.State.Connected ||
        hotspot is GlassesHotspotService.State.Scan || hotspot == GlassesHotspotService.State.Starting
}

@Composable
internal fun ConnectionCard(connection: Connection, showPhoto: Boolean, onReconnect: (() -> Unit)? = null) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val title = when (connection.hotspot) {
        GlassesHotspotService.State.Starting -> R.string.glasses_hotspot_starting
        is GlassesHotspotService.State.Scan -> R.string.companion_waiting
        else -> if (connection.connected) R.string.companion_connected else R.string.companion_offline
    }
    val subtitle = when {
        connection.hotspot is GlassesHotspotService.State.Connected ->
            stringResource(R.string.companion_hotspot_on)
        connection.direct -> stringResource(R.string.companion_server_connection)
        connection.lastSeen > 0 -> stringResource(R.string.companion_last_seen, displayDate(connection.lastSeen, locale))
        else -> stringResource(R.string.companion_no_connection)
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(Sage).padding(15.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!showPhoto) Icon(painterResource(R.drawable.companion_glasses), null,
                Modifier.size(37.dp), tint = Pine)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showPhoto) Box(Modifier.size(9.dp).background(
                        if (connection.connected) Pine else Color(0xFF7A837B), CircleShape))
                    Text(stringResource(title), fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
                }
                Text(subtitle, fontSize = 14.sp, lineHeight = 19.sp, color = CompanionMuted)
            }
            if (showPhoto) RokidPhoto(Modifier.weight(.85f).size(108.dp).clip(RoundedCornerShape(12.dp)))
            if (!showPhoto && connection.running) {
                OutlinedButton(onClick = { GlassesHotspotService.stop(context) }) {
                    Text(stringResource(R.string.glasses_hotspot_stop))
                }
            }
        }
        if (showPhoto && connection.running) {
            TextButton(onClick = { GlassesHotspotService.stop(context) }, Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.glasses_hotspot_stop))
            }
        }
        if (!connection.connected && !connection.running && onReconnect != null) {
            TextButton(onClick = onReconnect, Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.glasses_setup))
            }
        }
        if ((connection.hotspot as? GlassesHotspotService.State.Connected)?.pricesAvailable == false) {
            Text(stringResource(R.string.glasses_hotspot_prices_unavailable),
                fontSize = 13.sp, color = CompanionMuted)
        }
    }
}

@Composable
private fun RokidPhoto(modifier: Modifier) {
    val photo = ImageBitmap.imageResource(R.drawable.rokid_glasses)
    val painter = remember(photo) {
        // The vendor photo includes a label above the product. Frame the glasses in the device card.
        val left = photo.width / 20
        val top = photo.height / 4
        BitmapPainter(photo, IntOffset(left, top), IntSize(photo.width - 2 * left, photo.height - top - left))
    }
    Image(painter, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
}

@Composable
private fun ActivityPage(modifier: Modifier, entries: List<RecognitionEntry>, connection: Connection, onSetup: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val zone = ZoneId.systemDefault()
    val grouped = remember(entries, zone) { entries.groupBy { Instant.ofEpochMilli(it.shownAt).atZone(zone).toLocalDate() } }
    LazyColumn(modifier.padding(horizontal = 17.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { PageHeading(stringResource(R.string.companion_brand), Color.Unspecified) }
        item { ConnectionCard(connection, false, onSetup) }
        item {
            Text(stringResource(R.string.companion_history), Modifier.padding(top = 12.dp),
                fontSize = 27.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold)
        }
        if (grouped.isEmpty()) {
            item {
                Text(stringResource(R.string.companion_history_empty), Modifier.padding(vertical = 10.dp),
                    color = CompanionMuted, lineHeight = 22.sp)
            }
        }
        grouped.forEach { (date, events) ->
            item(key = date.toString()) {
                val day = if (date == LocalDate.now(zone)) stringResource(R.string.companion_today)
                else DateFormat.getDateInstance(DateFormat.LONG, locale).format(Date(events.first().shownAt))
                Text(day, color = Pine, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            items(events, key = { it.id }) { entry ->
                EntryRow(entry, locale) { selected = entry.id }
            }
        }
        item { Spacer(Modifier.size(8.dp)) }
    }
    entries.firstOrNull { it.id == selected }?.let { RecognitionDetails(it, locale) { selected = null } }
}

@Composable
private fun EntryRow(entry: RecognitionEntry, locale: Locale, open: () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ProductThumbnail(entry.imageUrl)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(entry.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 22.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (entry.hasPrice || entry.footnote.isNotBlank() || entry.primary.isNotBlank()) {
                    val headline = if (entry.hasPrice) listOf(entry.primary, entry.secondary)
                        .filter(String::isNotBlank).joinToString(" · ") else entry.footnote.ifBlank { entry.primary }
                    Text(headline, color = CompanionMuted, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (entry.footnote.isNotBlank()) {
                    Text(if (entry.hasPrice) entry.footnote else entry.primary,
                        color = CompanionMuted, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (!entry.hasPrice && entry.secondary.isNotBlank()) {
                    Text(entry.secondary, color = CompanionMuted, fontSize = 14.sp)
                }
            }
            Text(DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(Date(entry.shownAt)),
                fontSize = 13.sp, color = CompanionMuted)
            Text(forwardChevron(), color = CompanionMuted, fontSize = 24.sp)
        }
        HorizontalDivider(color = CompanionLine)
    }
}

@Composable
private fun RecognitionDetails(entry: RecognitionEntry, locale: Locale, close: () -> Unit) {
    val uri = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = close, title = { Text(entry.name, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(displayDate(entry.shownAt, locale), color = CompanionMuted)
                listOf(entry.primary, entry.secondary, entry.footnote).filter(String::isNotBlank).forEach { Text(it) }
                if (entry.code.isNotBlank()) Text(stringResource(R.string.companion_barcode, entry.code))
                if (entry.chain.isNotBlank() || entry.branch.isNotBlank()) {
                    Text(listOf(entry.chain, entry.branch).filter(String::isNotBlank).joinToString(" · "))
                }
                if (entry.provider.isNotBlank()) {
                    Text(if (entry.provider == "official") stringResource(R.string.companion_official_price) else entry.provider)
                }
                if (entry.publishedAt.isNotBlank()) Text(stringResource(R.string.companion_published, entry.publishedAt))
                if (safeHttps(entry.webUrl)) {
                    TextButton(onClick = { runCatching { uri.openUri(entry.webUrl) } }) {
                        Text(entry.webSource.ifBlank { stringResource(R.string.companion_product_source) })
                    }
                }
                if (safeHttps(entry.catalogUrl)) {
                    TextButton(onClick = { runCatching { uri.openUri(entry.catalogUrl) } }) { Text("Open Food Facts") }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.ok)) } },
    )
}

@Composable
private fun ProductThumbnail(url: String) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, url) {
        value = null
        val uri = runCatching { URI(url) }.getOrNull()
        if (!safeHttps(url) || uri?.host !in setOf("images.openfoodfacts.org", "static.openfoodfacts.org")) {
            return@produceState
        }
        value = withContext(Dispatchers.IO) { runCatching { loadThumbnail(context, checkNotNull(uri)) }.getOrNull() }
    }
    Box(Modifier.size(68.dp).clip(RoundedCornerShape(12.dp)).background(Sage), contentAlignment = Alignment.Center) {
        val photo = bitmap
        if (photo == null) Icon(painterResource(R.drawable.companion_package), null, Modifier.size(30.dp), tint = Pine)
        else Image(photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

private fun loadThumbnail(context: Context, uri: URI): ImageBitmap? {
    val dir = File(context.cacheDir, "glasses_thumbnails").apply { mkdirs() }
    val key = MessageDigest.getInstance("SHA-256").digest(uri.toASCIIString().toByteArray())
        .joinToString("") { "%02x".format(it) }
    val stored = File(dir, key)
    if (stored.isFile) BitmapFactory.decodeFile(stored.path)?.let { return it.asImageBitmap() }
    val connection = uri.toURL().openConnection() as HttpURLConnection
    val bytes = try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 3_000
        connection.readTimeout = 3_000
        if (connection.responseCode != 200 || connection.contentType?.startsWith("image/") != true) return null
        connection.inputStream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > 512 * 1024) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    } finally {
        connection.disconnect()
    }
    if (bytes.size > 512 * 1024) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 1..1024 || bounds.outHeight !in 1..1024) return null
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    runCatching {
        stored.writeBytes(bytes)
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(100)?.forEach { it.delete() }
    }
    return bitmap.asImageBitmap()
}

private fun safeHttps(value: String): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme.equals("https", ignoreCase = true) && uri.host != null && uri.userInfo == null &&
        uri.port in listOf(-1, 443)
}.getOrDefault(false)

@Composable
private fun CompanionSettings(
    modifier: Modifier, activity: MainActivity, model: MarketViewModel, locale: Locale, language: String,
    api: MarketApi, token: String?, connection: Connection,
) {
    val scope = rememberCoroutineScope()
    var cityMenu by remember { mutableStateOf(false) }
    var languageMenu by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val choices = listOf("" to stringResource(R.string.companion_system_language), "en" to "English",
        "he" to "עברית", "ar" to "العربية", "ru" to "Русский")
    val preferences = remember(activity) { activity.getSharedPreferences("market_preferences", Context.MODE_PRIVATE) }
    val current = preferences.getString("companion_language", "").orEmpty()
    LaunchedEffect(Unit) { model.loadCities() }
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 17.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeading(stringResource(R.string.companion_settings))
        Text(stringResource(R.string.companion_shopping_area), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Box {
            OutlinedButton(onClick = { cityMenu = true }) {
                Text(model.city.ifBlank { stringResource(R.string.all_areas) })
            }
            DropdownMenu(expanded = cityMenu, onDismissRequest = { cityMenu = false }) {
                (listOf("") + model.cities).distinct().forEach { city ->
                    DropdownMenuItem(text = { Text(city.ifBlank { stringResource(R.string.all_areas) }) },
                        onClick = { cityMenu = false; model.changeCity(city, language); message = 0 })
                }
            }
        }
        Text(stringResource(R.string.companion_language), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Box {
            OutlinedButton(onClick = { languageMenu = true }) {
                Text(choices.firstOrNull { it.first == current }?.second ?: locale.displayLanguage)
            }
            DropdownMenu(expanded = languageMenu, onDismissRequest = { languageMenu = false }) {
                choices.forEach { (code, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        languageMenu = false
                        if (code != current) {
                            preferences.edit().putString("companion_language", code).apply()
                            activity.recreate()
                        }
                    })
                }
            }
        }
        Button(enabled = !busy && (token != null || connection.running), onClick = {
            val city = model.city
            GlassesHotspotService.updateContext(activity, city, language)
            if (token == null) {
                message = R.string.glasses_updated
            } else {
                busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { api.updateGlasses(token, city, language) }
                        message = R.string.glasses_updated
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        message = R.string.glasses_error
                    } finally {
                        busy = false
                    }
                }
            }
        }) { Text(stringResource(R.string.glasses_apply_area)) }
        if (message != 0) Text(stringResource(message), color = CompanionMuted)
    }
}

@Composable
internal fun PageHeading(text: String, color: Color = CompanionInk) {
    Text(text, modifier = Modifier.padding(top = 18.dp, bottom = 4.dp),
        color = if (color == Color.Unspecified) Pine else color,
        fontSize = 35.sp, lineHeight = 41.sp, fontWeight = FontWeight.Black)
}

@Composable
internal fun forwardChevron() = if (androidx.compose.ui.platform.LocalLayoutDirection.current ==
    androidx.compose.ui.unit.LayoutDirection.Rtl) "‹" else "›"

private fun displayDate(millis: Long, locale: Locale) =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(millis))

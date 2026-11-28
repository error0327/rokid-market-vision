package dev.marketvision.app

import android.os.SystemClock
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private data class CachedLiveLookup(val result: Result, val expiresAt: Long)

@Composable
internal fun LiveProductHud(
    lookup: suspend (String) -> Result,
    onSelect: (String) -> Unit,
    onError: () -> Unit,
) {
    val tracker = remember { ProductTracks() }
    var anchors by remember { mutableStateOf(emptyMap<String, BarcodeAnchor>()) }
    val cache = remember { LruCache<String, CachedLiveLookup>(32) }
    val lookups = remember { Semaphore(2) }
    val visible = anchors.values.sortedBy { it.key }

    LaunchedEffect(tracker) {
        while (true) {
            delay(150)
            anchors = tracker.expire(SystemClock.elapsedRealtime())
        }
    }
    BarcodePreview(onError) { anchors = tracker.update(it, SystemClock.elapsedRealtime()) }
    ProductOverlay(visible) {
        for (anchor in visible) key(anchor.key) {
            var details by remember { mutableStateOf<Result?>(null) }
            LaunchedEffect(anchor.key) {
                while (true) {
                    val now = SystemClock.elapsedRealtime()
                    val entry = cache.get(anchor.key)?.takeIf { it.expiresAt > now } ?: lookups.withPermit {
                        val result = lookup(anchor.code)
                        val ttl = if (result.market == null) 10_000L else 60_000L
                        CachedLiveLookup(result, SystemClock.elapsedRealtime() + ttl)
                            .also { cache.put(anchor.key, it) }
                    }
                    details = entry.result
                    delay((entry.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(1))
                }
            }
            ProductLabel(anchor.code, details) { onSelect(anchor.code) }
        }
    }
}

@Composable
private fun ProductOverlay(anchors: List<BarcodeAnchor>, labels: @Composable () -> Unit) {
    SubcomposeLayout(Modifier.fillMaxSize()) { constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val cards = subcompose("labels", labels).map {
            it.measure(Constraints(maxWidth = (width * .49f).toInt(), maxHeight = height))
        }
        val placements = mutableListOf<LabelBounds>()
        cards.forEachIndexed { index, card ->
            placements += placeLabel(anchors[index].bounds, card.width, card.height, width, height, placements.lastOrNull())
        }
        val markers = subcompose("markers") {
            Canvas(Modifier.fillMaxSize()) {
                anchors.zip(placements).forEach { (anchor, label) ->
                    val bounds = anchor.bounds
                    val center = Offset(bounds.centerX * size.width, bounds.centerY * size.height)
                    val labelEdge = Offset(
                        center.x.coerceIn(label.left.toFloat(), label.right.toFloat()),
                        center.y.coerceIn(label.top.toFloat(), label.bottom.toFloat()),
                    )
                    drawLine(Laser, center, labelEdge, 1.dp.toPx())
                    drawRoundRect(
                        color = Laser,
                        topLeft = Offset(bounds.left * size.width, bounds.top * size.height),
                        size = Size((bounds.right - bounds.left) * size.width, (bounds.bottom - bounds.top) * size.height),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                        style = Stroke(1.5.dp.toPx()),
                    )
                }
            }
        }.single().measure(Constraints.fixed(width, height))
        layout(width, height) {
            markers.place(0, 0)
            cards.forEachIndexed { index, card ->
                card.place(placements[index].left, placements[index].top)
            }
        }
    }
}

@Composable
private fun ProductLabel(code: String, result: Result?, onSelect: () -> Unit) {
    val offer = result?.market?.offers?.firstOrNull { it.freshness == "fresh" }
    val shape = RoundedCornerShape(8.dp)
    Column(
        Modifier.widthIn(min = 112.dp, max = 160.dp)
            .background(Ink.copy(alpha = .93f), shape).border(1.dp, Laser, shape)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.product), onClick = onSelect)
            .padding(horizontal = 9.dp, vertical = 6.dp),
    ) {
        Text(result?.name ?: code, color = Laser, style = MaterialTheme.typography.labelLarge,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (offer == null) {
            val status = when {
                result == null -> R.string.hud_looking
                result.market == null -> R.string.prices_unavailable
                else -> R.string.no_fresh_price
            }
            Text(stringResource(status), color = Soft, style = MaterialTheme.typography.labelSmall, maxLines = 2)
        } else {
            Text(ils(offer.price), color = Laser, style = MaterialTheme.typography.titleMedium)
            val source = if (offer.source == "cheapersal") "Cheapersal" else offer.chain
            HudLabel(source)
            HudLabel(israelTime(offer.publishedAt ?: offer.updatedAt, compact = true))
        }
    }
}

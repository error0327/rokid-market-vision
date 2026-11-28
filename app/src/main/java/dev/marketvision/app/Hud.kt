package dev.marketvision.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency

@Composable
internal fun Hud(item: Result?, compared: List<Result>, isComparison: Boolean, isProduct: Boolean, busy: Boolean) {
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.fillMaxWidth().aspectRatio(480f / 398f)
        .background(Brush.radialGradient(listOf(ColorGreen, Ink)), shape).border(1.dp, Line, shape)) {
        Canvas(Modifier.fillMaxSize().padding(14.dp)) {
            for (fraction in 1..8) {
                val y = size.height * fraction / 9f
                drawLine(Line.copy(alpha = .21f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
        }
        Column(Modifier.fillMaxSize().padding(17.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                HudLabel(stringResource(R.string.hud_simulator), Modifier.weight(1f))
                HudLabel(stringResource(if (busy) R.string.hud_looking else R.string.hud_ready))
            }
            val offer = item?.market?.offers?.firstOrNull()
            when {
                busy -> HudCenter(stringResource(R.string.looking_up), item?.code.orEmpty())
                isComparison -> {
                    if (compared.isEmpty()) {
                        HudCenter(stringResource(R.string.compare), stringResource(R.string.add_products_hint))
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            compared.forEach { result ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(result.name ?: result.code, color = Laser, modifier = Modifier.weight(1f),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val price = result.market?.offers?.firstOrNull { it.freshness == "fresh" }?.price
                                    Text(price?.let { ils(it) } ?: stringResource(R.string.unknown), color = Soft)
                                }
                            }
                        }
                    }
                }
                item == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Reticle(Modifier.fillMaxWidth(.72f).height(72.dp))
                    HudCenter(stringResource(R.string.hud_aim), stringResource(R.string.hud_aim_detail))
                }
                isProduct -> HudCenter(item.name ?: item.code, item.product?.quantity ?: stringResource(R.string.product))
                offer != null -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HudLabel(if (offer.freshness == "fresh") stringResource(R.string.best_published)
                                 else stringResource(R.string.price_unconfirmed))
                        Text(item.name ?: item.code, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = Laser, style = MaterialTheme.typography.titleLarge)
                        Text(ils(offer.price), color = Laser, style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(offer.branch, color = Soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                else -> HudCenter(item.name ?: item.code, stringResource(
                    if (item.market == null) R.string.prices_unavailable else R.string.no_prices
                ))
            }
            val footer = when {
                !isProduct && !busy && offer != null -> {
                    val source = if (offer.source == "cheapersal") "Cheapersal" else offer.chain
                    "$source · ${israelTime(offer.publishedAt ?: offer.updatedAt)}"
                }
                item != null && !busy -> item.code
                else -> stringResource(R.string.hud_format)
            }
            HudLabel(footer)
        }
    }
}

private val ColorGreen = androidx.compose.ui.graphics.Color(0xFF142B1C)

@Composable
private fun HudCenter(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = Laser,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Soft,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun HudLabel(content: String, modifier: Modifier = Modifier) {
    Text(content, modifier, color = Soft, fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun Reticle(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val inset = 3.dp.toPx()
        val length = 18.dp.toPx()
        val stroke = 2.dp.toPx()
        for ((x, dx) in listOf(inset to 1, size.width - inset to -1)) {
            for ((y, dy) in listOf(inset to 1, size.height - inset to -1)) {
                drawLine(Laser, Offset(x, y), Offset(x + length * dx, y), stroke)
                drawLine(Laser, Offset(x, y), Offset(x, y + length * dy), stroke)
            }
        }
        drawLine(Laser.copy(alpha = .5f), Offset(inset, center.y), Offset(size.width - inset, center.y), stroke / 2)
    }
}

@Composable
internal fun ils(value: BigDecimal): String {
    val locale = LocalConfiguration.current.locales[0]
    return NumberFormat.getCurrencyInstance(locale).apply { currency = Currency.getInstance("ILS") }.format(value)
}

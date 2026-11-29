package dev.marketvision.app

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun PriceDetails(result: PriceResult?, city: String, scopeLabel: String? = null) {
    Text(stringResource(R.string.branch_prices), style = MaterialTheme.typography.titleLarge, color = Laser)
    if (result == null) {
        Text(stringResource(R.string.prices_unavailable), color = Soft)
        return
    }
    val scope = scopeLabel ?: city.ifEmpty { stringResource(R.string.all_areas) }
    Text(stringResource(R.string.results_scope, result.matchedBranches, scope), color = Soft)
    if (result.offers.isEmpty()) {
        Text(stringResource(if (result.coverage == 0) R.string.no_branch_data else R.string.no_prices), color = Soft)
        return
    }
    val fresh = result.offers.filter { it.freshness == "fresh" }
    val savings = fresh.lastOrNull()?.price?.subtract(fresh.first().price)
    if (savings != null && savings.signum() > 0) {
        Text(stringResource(R.string.savings, ils(savings)), color = Laser)
    }
    result.offers.forEach { offer ->
        DetailCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(offer.branch, style = MaterialTheme.typography.titleMedium)
                    Text(listOfNotNull(offer.chain, offer.city?.takeIf { it.isNotEmpty() },
                        offer.address?.takeIf { it.isNotEmpty() }).joinToString(" · "), color = Soft)
                    offer.distanceKm?.let { Text(stringResource(R.string.branch_distance, it), color = Soft) }
                }
                Text(ils(offer.price), color = Laser, style = MaterialTheme.typography.titleLarge)
            }
            UnitPrices(offer)
            if (offer.promotion != null) {
                Text(stringResource(R.string.promotion, offer.promotion), color = Laser)
                if (offer.promotionRequiresClub) Text(stringResource(R.string.membership), color = Soft)
                offer.promotionMin?.let { Text(stringResource(R.string.promotion_min, it), color = Soft) }
                offer.promotionTerms?.let { Text(it, color = Soft) }
                offer.promotionValidUntil?.let { Text(stringResource(R.string.valid_until, israelTime(it)), color = Soft) }
            }
            val status = when (offer.freshness) {
                "fresh" -> R.string.fresh
                "stale" -> R.string.stale
                else -> R.string.freshness_unknown
            }
            Text(stringResource(status), color = Soft)
            offer.publishedAt?.let { Text(stringResource(R.string.published_at, israelTime(it)), color = Soft) }
            Text(stringResource(R.string.price_updated_at, israelTime(offer.updatedAt)), color = Soft)
            SourceLink(if (offer.source == "cheapersal") "Cheapersal" else offer.chain, offer.sourceUrl)
            if (!offer.address.isNullOrBlank()) {
                val maps = LocalUriHandler.current
                val destination = listOfNotNull(offer.address, offer.city, "Israel").joinToString(", ")
                TextButton(onClick = {
                    val url = "https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(destination)
                    runCatching { maps.openUri(url) }
                }) { Text(stringResource(R.string.branch_directions)) }
            }
        }
    }
}

@Composable
private fun UnitPrices(offer: Offer) {
    val units = mapOf("per_100g" to R.string.per_100g, "per_kg" to R.string.per_kg, "per_l" to R.string.per_l)
    val lines = units.mapNotNull { (key, label) ->
        offer.unitPrices[key]?.toBigDecimalOrNull()?.let { stringResource(label, ils(it)) }
    }
    if (lines.isNotEmpty()) Text(lines.joinToString(" · "), color = Soft)
}

@Composable
internal fun ProductDetails(result: Result, preferences: List<String>) {
    val facts = result.product
    Text(stringResource(R.string.product), style = MaterialTheme.typography.titleLarge, color = Laser)
    if (facts == null) {
        Text(stringResource(if (result.productUnavailable) R.string.facts_unavailable else R.string.no_facts), color = Soft)
        return
    }
    DetailCard {
        facts.cachedAt?.let { Text(stringResource(R.string.cached_facts, israelTime(it)), color = Soft) }
        facts.brand?.let { Text(it) }
        facts.quantity?.let { Text(it, color = Soft) }
        Text(stringResource(R.string.ingredients), style = MaterialTheme.typography.titleMedium, color = Laser)
        Text(facts.ingredients ?: stringResource(R.string.unknown))
        PreferenceMatches(facts, preferences)
        Text(stringResource(R.string.allergens), style = MaterialTheme.typography.titleMedium, color = Laser)
        Text(facts.allergens.takeUnless { it.isEmpty() }?.joinToString(", ") { label(it) }
            ?: stringResource(R.string.unknown))
        if (facts.traces.isNotEmpty()) {
            Text(stringResource(R.string.traces, facts.traces.joinToString(", ") { label(it) }), color = Soft)
        }
        Text(stringResource(R.string.check_packaging), color = Soft)
    }
    DetailCard {
        Text(stringResource(R.string.nutrition), style = MaterialTheme.typography.titleMedium, color = Laser)
        val nutrients = mapOf(
            "kcal" to R.string.energy, "protein" to R.string.protein, "carbs" to R.string.carbs,
            "sugar" to R.string.sugars, "fat" to R.string.fat, "salt" to R.string.salt,
        )
        if (facts.nutrition.isEmpty()) Text(stringResource(R.string.unknown), color = Soft)
        nutrients.forEach { (key, label) ->
            facts.nutrition[key]?.let {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(label))
                    Text(stringResource(if (key == "kcal") R.string.calories else R.string.grams, it))
                }
            }
        }
        Text(stringResource(R.string.product_updated, israelTime(facts.updatedAt)), color = Soft)
        SourceLink("Open Food Facts", facts.sourceUrl)
    }
}

@Composable
internal fun CompareDetails(items: List<Result>, preferences: List<String>, onRemove: (Result) -> Unit) {
    Text(stringResource(R.string.compare), style = MaterialTheme.typography.titleLarge, color = Laser)
    if (items.size < 2) Text(stringResource(R.string.add_products_hint), color = Soft)
    if (items.size >= 2 && preferences.isNotEmpty()) {
        val suggested = items.mapNotNull { item ->
            val offer = item.market?.offers?.firstOrNull { it.freshness == "fresh" }
            if (offer == null || preferenceMatches(item.product, preferences)?.isEmpty() != true) null
            else item to offer.price
        }.minByOrNull { it.second }?.first
        Text(if (suggested == null) stringResource(R.string.recommendation_no_match)
            else stringResource(R.string.recommendation_price, suggested.name ?: suggested.code), color = Laser)
    }
    items.forEach { item ->
        DetailCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(item.name ?: item.code, modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { onRemove(item) }) { Text(stringResource(R.string.remove_compare)) }
            }
            item.product?.quantity?.let { Text(it, color = Soft) }
            PreferenceMatches(item.product, preferences)
            item.product?.nutrition?.get("sugar")?.let {
                Text("${stringResource(R.string.sugars)} · ${stringResource(R.string.grams, it)}", color = Soft)
            }
            val offer = item.market?.offers?.firstOrNull { it.freshness == "fresh" }
            if (offer == null) {
                Text(stringResource(R.string.no_fresh_price), color = Soft)
            } else {
                Text(stringResource(R.string.price_at_branch, ils(offer.price), offer.branch), color = Laser)
                UnitPrices(offer)
                val time = offer.publishedAt ?: offer.updatedAt
                Text(stringResource(if (offer.publishedAt != null) R.string.published_at else R.string.price_updated_at,
                    israelTime(time)), color = Soft)
                SourceLink(if (offer.source == "cheapersal") "Cheapersal" else offer.chain, offer.sourceUrl)
            }
        }
    }
}

@Composable
private fun PreferenceMatches(product: Product?, preferences: List<String>) {
    if (preferences.isEmpty()) return
    val matches = preferenceMatches(product, preferences)
    if (matches == null) Text(stringResource(R.string.ingredient_unchecked), color = Soft)
    else if (matches.isNotEmpty()) Text(stringResource(R.string.ingredient_matches, matches.joinToString(", ")), color = Laser)
}

@Composable
private fun DetailCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().background(Panel, shape).border(1.dp, Line, shape).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp), content = content)
}

@Composable
private fun SourceLink(name: String, url: String) {
    val handler = LocalUriHandler.current
    TextButton(onClick = { if (url.startsWith("https://")) runCatching { handler.openUri(url) } }) {
        Text(stringResource(R.string.source, name))
    }
}

@Composable
internal fun israelTime(value: String?, compact: Boolean = false): String {
    val locale = LocalConfiguration.current.locales[0]
    return value?.let {
        runCatching {
            val formatter = if (compact) DateTimeFormatter.ofPattern("d MMM HH:mm", locale) else
                DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
            OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.of("Asia/Jerusalem")).format(formatter)
        }.getOrNull()
    } ?: stringResource(R.string.unknown)
}

private fun label(value: String) = value.substringAfter(':').replace('-', ' ')

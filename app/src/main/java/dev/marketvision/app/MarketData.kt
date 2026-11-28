package dev.marketvision.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class Product(
    val name: String?,
    val brand: String?,
    val quantity: String?,
    val ingredients: String?,
    val allergens: List<String>,
    val traces: List<String>,
    val nutrition: Map<String, String>,
    val sourceUrl: String,
    val updatedAt: String?,
)

data class Offer(
    val name: String?,
    val chain: String,
    val branch: String,
    val city: String?,
    val address: String?,
    val price: BigDecimal,
    val unitPrices: Map<String, String>,
    val source: String,
    val sourceUrl: String,
    val publishedAt: String?,
    val updatedAt: String?,
    val freshness: String,
    val promotion: String?,
    val promotionValidUntil: String?,
    val promotionRequiresClub: Boolean,
)

data class PriceResult(val offers: List<Offer>, val matchedBranches: Int, val coverage: Int)

data class Result(
    val code: String,
    val product: Product?,
    val market: PriceResult?,
    val productUnavailable: Boolean,
) {
    val name: String? get() = product?.name ?: market?.offers?.firstNotNullOfOrNull { it.name }
}

class MarketApi(private val base: String) {
    fun cities(): List<String> = JSONArray(requireNotNull(get("/v1/cities"))).strings()

    fun product(code: String, language: String): Product? {
        val data = JSONObject(get("/v1/products/$code?lang=$language", allowMissing = true) ?: return null)
        return Product(data.string("name"), data.string("brand"), data.string("quantity"),
            data.string("ingredients"), data.optJSONArray("allergens").strings(),
            data.optJSONArray("traces").strings(), data.optJSONObject("nutrition").strings(),
            data.getString("source_url"), data.string("updated_at"))
    }

    fun prices(code: String, city: String): PriceResult {
        val data = JSONObject(requireNotNull(get("/v1/prices/$code?city=${encode(city)}")))
        val rows = data.getJSONArray("offers")
        val offers = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            Offer(row.string("name"), row.getString("chain"), row.getString("branch"),
                row.string("city"), row.string("address"), row.getString("price").toBigDecimal(),
                row.optJSONObject("unit_prices").strings(), row.getString("source"),
                row.getString("source_url"), row.string("published_at"), row.string("price_updated_at"),
                row.getString("freshness"), row.string("promotion"), row.string("promotion_valid_until"),
                row.optBoolean("promotion_requires_club"))
        }
        return PriceResult(offers, data.getInt("matched_branches"), data.getInt("coverage"))
    }

    private fun get(path: String, allowMissing: Boolean = false): String? {
        if (base.isBlank()) throw IOException("Market API URL is unset")
        val connection = URI.create(base.trimEnd('/') + path).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            return when (val status = connection.responseCode) {
                200 -> connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                404 -> if (allowMissing) null else throw IOException("Market API returned $status")
                else -> throw IOException("Market API returned $status")
            }
        } finally {
            connection.disconnect()
        }
    }
}

fun retailBarcode(value: String): Boolean {
    if (value.length !in setOf(8, 12, 13, 14) || value.any { it !in '0'..'9' } || value.all { it == '0' }) return false
    return value.reversed().mapIndexed { index, digit ->
        digit.digitToInt() * if (index % 2 == 1) 3 else 1
    }.sum() % 10 == 0
}

private fun encode(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8.name())
private fun JSONObject.string(key: String) = if (isNull(key)) null else getString(key).takeIf(String::isNotBlank)
private fun JSONArray?.strings(): List<String> = this?.let { array -> List(length()) { array.getString(it) } }.orEmpty()
private fun JSONObject?.strings(): Map<String, String> =
    this?.let { item -> item.keys().asSequence().associateWith { item.getString(it) } }.orEmpty()

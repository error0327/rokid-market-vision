package dev.marketvision.app

import dev.marketvision.link.RelayProtocol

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
    val cachedAt: String? = null,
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
    val distanceKm: Double? = null,
    val promotionMin: String? = null,
    val promotionTerms: String? = null,
)

data class PriceResult(val offers: List<Offer>, val matchedBranches: Int, val coverage: Int)
internal data class ShoppingItem(val code: String, val name: String?, val quantity: Int)
internal data class BasketQuote(val chain: String, val branch: String, val city: String?, val total: BigDecimal,
                                val missing: List<String>, val publishedAt: String, val sourceUrl: String)
internal data class PricePoint(val chain: String, val branch: String, val branchId: String,
                               val time: String, val price: BigDecimal)

class MarketHttpError(val status: Int) : IOException("Market API returned $status")

data class Result(
    val code: String,
    val product: Product?,
    val market: PriceResult?,
    val productUnavailable: Boolean,
) {
    val name: String? get() = product?.name ?: market?.offers?.firstNotNullOfOrNull { it.name }
}

class MarketApi internal constructor(private val base: String, private val cache: ProductCache? = null) {
    fun cities(): List<String> = JSONArray(requireNotNull(get("/v1/cities"))).strings()

    fun product(code: String, language: String): Product? {
        val key = "${code.padStart(14, '0')}:$language"
        val payload = try {
            get("/v1/products/$code?lang=$language", allowMissing = true)
        } catch (error: IOException) {
            val stored = runCatching { cache?.get(key) }.getOrNull() ?: throw error
            return decodeProduct(stored.first, stored.second)
        }
        if (payload == null) {
            runCatching { cache?.remove(key) }
            return null
        }
        return decodeProduct(payload).also { runCatching { cache?.put(key, payload) } }
    }

    private fun decodeProduct(payload: String, cachedAt: String? = null): Product {
        val data = JSONObject(payload)
        return Product(data.string("name"), data.string("brand"), data.string("quantity"),
            data.string("ingredients"), data.optJSONArray("allergens").strings(),
            data.optJSONArray("traces").strings(), data.optJSONObject("nutrition").strings(),
            data.getString("source_url"), data.string("updated_at"), cachedAt)
    }

    fun prices(code: String, city: String): PriceResult {
        val data = JSONObject(requireNotNull(get("/v1/prices/$code?city=${encode(city)}")))
        return decodePrices(data)
    }

    fun nearby(code: String, latitude: Double, longitude: Double, radiusKm: Int): PriceResult {
        val payload = JSONObject().put("code", code).put("latitude", latitude).put("longitude", longitude)
            .put("radius_km", radiusKm)
        return decodePrices(JSONObject(requireNotNull(request("/v1/prices/nearby", method = "POST", body = payload))))
    }

    private fun decodePrices(data: JSONObject): PriceResult {
        val rows = data.getJSONArray("offers")
        val offers = List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            Offer(row.string("name"), row.getString("chain"), row.getString("branch"),
                row.string("city"), row.string("address"), row.getString("price").toBigDecimal(),
                row.optJSONObject("unit_prices").strings(), row.getString("source"),
                row.getString("source_url"), row.string("published_at"), row.string("price_updated_at"),
                row.getString("freshness"), row.string("promotion"), row.string("promotion_valid_until"),
                row.optBoolean("promotion_requires_club"), if (row.isNull("distance_km")) null else row.getDouble("distance_km"),
                row.string("promotion_min_quantity"), row.string("promotion_terms"))
        }
        return PriceResult(offers, data.getInt("matched_branches"), data.getInt("coverage"))
    }

    internal fun quote(items: List<ShoppingItem>, city: String): List<BasketQuote> {
        val lines = JSONArray()
        items.forEach { item -> lines.put(JSONObject().put("code", item.code).put("quantity", item.quantity)) }
        val body = JSONObject().put("city", city).put("items", lines)
        val rows = JSONObject(requireNotNull(request("/v1/basket/quote", method = "POST", body = body)))
            .getJSONArray("branches")
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            BasketQuote(row.getString("chain"), row.getString("branch"), row.string("city"),
                row.getString("total").toBigDecimal(), row.getJSONArray("missing").strings(),
                row.getString("published_at"), row.getString("source_url"))
        }
    }

    internal fun history(code: String, city: String): List<PricePoint> {
        require(retailBarcode(code))
        val rows = JSONObject(requireNotNull(get("/v1/history/$code?city=${encode(city)}"))).getJSONArray("entries")
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            PricePoint(row.getString("chain"), row.getString("branch"), row.getString("branch_key"),
                row.getString("published_at"), row.getString("price").toBigDecimal())
        }
    }

    fun claimGlasses(code: String, city: String, language: String, previous: String?): String =
        JSONObject(requireNotNull(request("/v1/wearable/claim", method = "POST", token = previous,
            body = context(city, language).put("code", code)))).getString("token")

    internal fun startGlassesPairing(): JSONObject =
        JSONObject(requireNotNull(request("/v1/wearable/pairings", method = "POST", expectedStatus = 201)))

    internal fun relayGlasses(incoming: RelayProtocol.Request): RelayProtocol.Response {
        require(incoming.wearable())
        val body = incoming.body().takeIf { it.isNotEmpty() }?.let(::JSONObject)
        return try {
            val response = request("/v1/wearable" + incoming.path(), method = incoming.method(),
                token = incoming.token(), body = body, limit = 1024 * 1024)
            RelayProtocol.Response(if (response == null) 204 else 200, response.orEmpty())
        } catch (error: MarketHttpError) {
            RelayProtocol.Response(error.status, "")
        }
    }

    internal fun glassesActivity(token: String): JSONObject = JSONObject(requireNotNull(
        request("/v1/wearable/activity", token = token, limit = 1024 * 1024)
    ))

    fun updateGlasses(token: String, city: String, language: String) {
        request("/v1/wearable/context", method = "PUT", token = token, body = context(city, language))
    }

    fun disconnectGlasses(token: String) {
        request("/v1/wearable/session", method = "DELETE", token = token)
    }

    internal fun analyzeLabel(jpeg: String, language: String, access: String): Pair<String, String> {
        if (!base.startsWith("https://")) throw IOException("Label analysis requires HTTPS")
        val body = JSONObject().put("jpeg", jpeg).put("language", language).put("consent", true)
        val result = JSONObject(requireNotNull(request("/v1/packaging/analyze", method = "POST",
            token = access, body = body, readTimeout = 40_000)))
        return result.getString("provider") to result.getString("text")
    }

    private fun context(city: String, language: String) = JSONObject().put("city", city).put("language", language)

    private fun get(path: String, allowMissing: Boolean = false) = request(path, allowMissing)

    private fun request(path: String, allowMissing: Boolean = false, method: String = "GET",
                        token: String? = null, body: JSONObject? = null, readTimeout: Int = 12_000,
                        expectedStatus: Int = 200, limit: Int = Int.MAX_VALUE): String? {
        if (base.isBlank()) throw IOException("Market API URL is unset")
        val connection = URI.create(base.trimEnd('/') + path).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = readTimeout
            connection.instanceFollowRedirects = false
            connection.requestMethod = method
            connection.setRequestProperty("Accept", "application/json")
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            return when (val status = connection.responseCode) {
                expectedStatus -> connection.inputStream.use { input ->
                    val bytes = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count > limit - bytes.size()) throw IOException("Market response exceeds limit")
                        bytes.write(buffer, 0, count)
                    }
                    String(bytes.toByteArray(), Charsets.UTF_8)
                }
                204 -> null
                404 -> if (allowMissing) null else throw MarketHttpError(status)
                else -> throw MarketHttpError(status)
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

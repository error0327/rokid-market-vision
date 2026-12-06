package dev.marketvision.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal class RecognitionEntry private constructor(
    val id: String,
    val revision: Int,
    val shownAt: Long,
    private val data: JSONObject,
) {
    val name get() = field("name")
    val primary get() = field("primary")
    val secondary get() = field("secondary")
    val footnote get() = field("footnote")
    val code get() = field("code")
    val chain get() = field("chain")
    val branch get() = field("branch")
    val provider get() = field("provider")
    val publishedAt get() = field("published_at")
    val webSource get() = field("web_source")
    val webUrl get() = field("web_url")
    val catalogUrl get() = field("catalog_url")
    val imageUrl get() = field("image_url")
    val hasPrice get() = data.optBoolean("has_price")
    fun json() = data

    private fun field(key: String) = if (data.isNull(key)) "" else data.optString(key)

    companion object {
        private val eventId = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val fields = mapOf(
            "name" to 240, "primary" to 400, "secondary" to 240, "footnote" to 400,
            "code" to 14, "chain" to 120, "branch" to 200, "provider" to 120, "published_at" to 80,
            "web_source" to 255, "web_url" to 1000, "catalog_url" to 300, "image_url" to 350,
        )

        fun read(data: JSONObject): RecognitionEntry? {
            val id = data.optString("id")
            val revision = data.optInt("revision", 0)
            val at = data.optLong("shown_at", 0)
            if (!eventId.matches(id) || revision !in 1..10000 || at !in 1L until 4102444800000L ||
                (data.opt("name") as? String).isNullOrBlank()) return null
            val clean = JSONObject().put("id", id).put("revision", revision).put("shown_at", at)
                .put("has_price", data.optBoolean("has_price"))
            fields.forEach { (key, limit) ->
                val value = data.opt(key) as? String ?: return@forEach
                if (value.codePointCount(0, value.length) > limit) return null
                if (key != "code" || value.matches(Regex("[0-9]{8,14}"))) clean.put(key, value)
            }
            return RecognitionEntry(id, revision, at, clean)
        }

        fun readAll(data: JSONArray): List<RecognitionEntry> =
            (0 until data.length()).mapNotNull { data.optJSONObject(it)?.let(::read) }
    }
}

internal class RecognitionHistory private constructor(context: Context) {
    private val preferences = context.getSharedPreferences("glasses_activity", Context.MODE_PRIVATE)
    private val mutableEntries = MutableStateFlow(
        runCatching { RecognitionEntry.readAll(JSONArray(preferences.getString("entries", "[]"))) }.getOrDefault(emptyList())
    )
    private val mutableLastSeen = MutableStateFlow(preferences.getLong("last_seen", 0))
    val entries = mutableEntries.asStateFlow()
    val lastSeen = mutableLastSeen.asStateFlow()

    @Synchronized
    fun merge(incoming: List<RecognitionEntry>) {
        if (incoming.isEmpty()) return
        val existing = mutableEntries.value.associateByTo(mutableMapOf(), RecognitionEntry::id)
        for (event in incoming) {
            val previous = existing[event.id]
            if (previous == null || (event.revision > previous.revision && previous.shownAt == event.shownAt)) {
                existing[event.id] = event
            }
        }
        val latest = existing.values.sortedWith(compareByDescending<RecognitionEntry> { it.shownAt }.thenBy { it.id }).take(100)
        if (latest == mutableEntries.value) return
        preferences.edit().putString("entries", JSONArray(latest.map(RecognitionEntry::json)).toString()).apply()
        mutableEntries.value = latest
    }

    @Synchronized
    fun seen(at: Long) {
        if (at <= mutableLastSeen.value) return
        preferences.edit().putLong("last_seen", at).apply()
        mutableLastSeen.value = at
    }

    companion object {
        @Volatile private var instance: RecognitionHistory? = null

        fun get(context: Context): RecognitionHistory = instance ?: synchronized(this) {
            instance ?: RecognitionHistory(context.applicationContext).also { instance = it }
        }
    }
}

package dev.marketvision.app

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MarketViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = application.getSharedPreferences("market_preferences", Context.MODE_PRIVATE)
    private val api = MarketApi(BuildConfig.API_URL, ProductCache(application))
    private var request: Job? = null

    var result by mutableStateOf<Result?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var city by mutableStateOf(preferences.getString("city", "").orEmpty())
        private set
    var cities by mutableStateOf(emptyList<String>())
        private set
    var pinned by mutableStateOf(emptyList<Result>())
        private set
    var preferencesText by mutableStateOf(preferences.getString("ingredient_preferences", "").orEmpty())
        private set

    fun saveIngredients(value: String) {
        preferencesText = value
        preferences.edit().putString("ingredient_preferences", value).apply()
    }

    fun loadCities() {
        viewModelScope.launch {
            cities = attempt { withContext(Dispatchers.IO) { api.cities() } }.orEmpty()
        }
    }

    fun changeCity(value: String, language: String) {
        if (city == value) return
        city = value
        preferences.edit().putString("city", value).apply()
        pinned = emptyList()
        result?.let { lookup(it.code, language) }
    }

    fun lookup(code: String, language: String) {
        if (!retailBarcode(code)) return
        request?.cancel()
        val scope = city
        result = Result(code, null, null, false)
        busy = true
        request = viewModelScope.launch {
            val factsRequest = async(Dispatchers.IO) { attempt { api.product(code, language) to true } }
            val market = withContext(Dispatchers.IO) { attempt { api.prices(code, scope) } }
            val facts = factsRequest.await()
            result = Result(code, facts?.first, market, facts == null)
            pinned = pinned.map { if (sameCode(it.code, code)) checkNotNull(result) else it }
            busy = false
        }
    }

    suspend fun lookupForHud(code: String, language: String): Result {
        val area = city
        return withContext(Dispatchers.IO) {
            val market = attempt { api.prices(code, area) }
            val facts = if (market != null && market.offers.none { it.name != null }) {
                attempt { api.product(code, language) to true }
            } else {
                null
            }
            Result(code, facts?.first, market, facts == null)
        }
    }

    fun togglePin(item: Result) {
        if (pinned.any { sameCode(it.code, item.code) }) {
            pinned = pinned.filterNot { sameCode(it.code, item.code) }
        } else if (pinned.size < 4) {
            pinned = pinned + item
        }
    }

    private suspend fun <T> attempt(action: suspend () -> T): T? = try {
        action()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private fun sameCode(first: String, second: String) = first.padStart(14, '0') == second.padStart(14, '0')
}

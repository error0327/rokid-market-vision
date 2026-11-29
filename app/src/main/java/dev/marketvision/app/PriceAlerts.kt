package dev.marketvision.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Currency

private const val JOB_ID = 2405
private const val CHANNEL = "published_price_alerts"

private data class Watch(val code: String, val city: String, val name: String, val baseline: BigDecimal) {
    val key get() = "${code.padStart(14, '0')}:$city"
}

private class Watches(context: Context) {
    private val prefs = context.getSharedPreferences("price_alerts", Context.MODE_PRIVATE)

    fun all(): List<Watch> = prefs.all.values.mapNotNull { raw ->
        runCatching {
            val row = JSONObject(raw as String)
            Watch(row.getString("code"), row.getString("city"), row.getString("name"),
                row.getString("baseline").toBigDecimal())
        }.getOrNull()
    }

    fun save(watch: Watch) {
        val row = JSONObject().put("code", watch.code).put("city", watch.city).put("name", watch.name)
            .put("baseline", watch.baseline.toPlainString())
        prefs.edit().putString(watch.key, row.toString()).apply()
    }

    fun remove(key: String) = prefs.edit().remove(key).apply()
}

@Composable
internal fun WatchPrice(item: Result, city: String) {
    val context = LocalContext.current
    val store = remember(context) { Watches(context) }
    val price = item.market?.offers?.firstOrNull { it.freshness == "fresh" }?.price
    val current = price?.let { Watch(item.code, city, item.name ?: item.code, it) }
    val key = "${item.code.padStart(14, '0')}:$city"
    var watching by remember(key) { mutableStateOf(store.all().any { it.key == key }) }
    var message by remember(key) { mutableStateOf<Int?>(null) }

    fun start() {
        if (current == null) return
        if (store.all().size >= 12) {
            message = R.string.watch_limit
            return
        }
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, PriceAlertJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(6 * 60 * 60 * 1_000L)
            .setPersisted(true).build()
        store.save(current)
        val scheduled = runCatching {
            scheduler?.getPendingJob(JOB_ID) != null || scheduler?.schedule(job) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)
        if (scheduled) watching = true
        else {
            store.remove(key)
            message = R.string.watch_unavailable
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else message = R.string.watch_unavailable
    }
    if (current != null || watching) {
        TextButton(onClick = {
            message = null
            if (watching) {
                store.remove(key)
                if (store.all().isEmpty()) context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
                watching = false
            } else if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                start()
            }
        }) { Text(stringResource(if (watching) R.string.watch_stop else R.string.watch_start)) }
    }
    message?.let { Text(stringResource(it), color = Soft) }
}

class PriceAlertJob : JobService() {
    private var pending: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val manager = getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled() || (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED)) return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.watch_channel),
            NotificationManager.IMPORTANCE_DEFAULT))
        val store = Watches(this)
        val api = MarketApi(BuildConfig.API_URL)
        val currency = NumberFormat.getCurrencyInstance(resources.configuration.locales[0])
            .apply { currency = Currency.getInstance("ILS") }
        pending = CoroutineScope(Dispatchers.Main).launch {
            try {
                for (watch in store.all()) {
                    val offer = withContext(Dispatchers.IO) {
                        runCatching { api.prices(watch.code, watch.city) }.getOrNull()?.offers
                            ?.firstOrNull { it.freshness == "fresh" }
                    } ?: continue
                    val latest = store.all().find { it.key == watch.key } ?: continue
                    if (offer.price >= latest.baseline || !manager.areNotificationsEnabled()) continue
                    val open = PendingIntent.getActivity(this@PriceAlertJob, watch.key.hashCode(),
                        Intent(this@PriceAlertJob, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                    val notice = Notification.Builder(this@PriceAlertJob, CHANNEL)
                        .setSmallIcon(android.R.drawable.stat_notify_more)
                        .setContentTitle(watch.name)
                        .setContentText(getString(R.string.watch_lower, currency.format(offer.price), offer.branch))
                        .setContentIntent(open)
                        .setAutoCancel(true).build()
                    try {
                        manager.notify(watch.key.hashCode(), notice)
                        store.save(latest.copy(baseline = offer.price))
                    } catch (_: SecurityException) {
                        break
                    }
                }
            } catch (error: CancellationException) {
                return@launch
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        pending?.cancel()
        pending = null
        return true
    }
}

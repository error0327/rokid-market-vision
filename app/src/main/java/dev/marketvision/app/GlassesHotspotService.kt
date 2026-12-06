package dev.marketvision.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.marketvision.link.HotspotOffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom
import java.util.concurrent.Executors

internal class GlassesHotspotService : Service() {
    sealed interface State {
        data object Off : State
        data object Starting : State
        class Scan(val offer: HotspotOffer) : State
        data class Connected(val pricesAvailable: Boolean? = null) : State
        class Failed(val message: Int) : State
    }

    private val main = Handler(Looper.getMainLooper())
    private val relayThread = Executors.newSingleThreadExecutor()
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var relay: GlassesHotspotRelay? = null
    private var starting = false
    private var stopping = false
    @Volatile private var shoppingContext = "" to "en"
    private val peerTimeout = Runnable { if (!stopping) stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopping = true
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == APPLY_CONTEXT) {
            if (starting && !stopping) {
                shoppingContext = contextFrom(intent)
                relay?.updateContext(shoppingContext.first, shoppingContext.second)
            }
            return START_NOT_STICKY
        }
        if (starting || intent == null) return START_NOT_STICKY
        starting = true
        mutableState.value = State.Starting
        startForeground(NOTIFICATION, notification())
        shoppingContext = contextFrom(intent)
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(hotspot: WifiManager.LocalOnlyHotspotReservation) {
                    if (stopping) {
                        hotspot.close()
                        return
                    }
                    reservation = hotspot
                    prepareRelay(hotspot)
                }

                override fun onStopped() = fail(R.string.glasses_hotspot_stopped)

                override fun onFailed(reason: Int) = fail(R.string.glasses_hotspot_failed)
            }, main)
        } catch (_: SecurityException) {
            fail(R.string.glasses_hotspot_permission)
        } catch (_: IllegalStateException) {
            fail(R.string.glasses_hotspot_failed)
        }
        main.postDelayed({
            if (mutableState.value == State.Starting) fail(R.string.glasses_hotspot_failed)
        }, 25_000)
        return START_NOT_STICKY
    }

    private fun contextFrom(intent: Intent) = intent.getStringExtra("city").orEmpty() to
        (intent.getStringExtra("language") ?: "en")

    private fun prepareRelay(hotspot: WifiManager.LocalOnlyHotspotReservation) {
        relayThread.execute {
            try {
                val code = HotspotOffer.encodeBytes(ByteArray(32).also(SecureRandom()::nextBytes))
                val expiresAt = SystemClock.elapsedRealtime() + OFFER_MS
                val (city, language) = shoppingContext
                val history = RecognitionHistory.get(this)
                GlassesHotspotRelay(
                    MarketApi(BuildConfig.API_URL), getSharedPreferences("glasses_session", MODE_PRIVATE),
                    city, language, history, code, expiresAt,
                    onPaired = { main.post {
                        if (!stopping) {
                            history.seen(System.currentTimeMillis())
                            mutableState.value = State.Connected()
                        }
                    } },
                    onPricesAvailable = { available ->
                        main.post { if (!stopping && mutableState.value is State.Connected) {
                            mutableState.value = State.Connected(available)
                        } }
                    },
                    onDisconnected = { main.postDelayed({ if (!stopping) stopSelf() }, 250) },
                    onActivity = { main.post {
                        if (!stopping) {
                            main.removeCallbacks(peerTimeout)
                            main.postDelayed(peerTimeout, 45_000)
                        }
                    } },
                ).use { listener ->
                    val offer = HotspotOffer(hotspotCredentials(hotspot, listener), code)
                    main.post {
                        if (stopping) {
                            listener.close()
                        } else {
                            relay = listener
                            listener.updateContext(shoppingContext.first, shoppingContext.second)
                            mutableState.value = State.Scan(offer)
                            main.postDelayed({
                                if (!listener.paired) fail(R.string.glasses_hotspot_expired)
                            }, (expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                        }
                    }
                    listener.serve()
                }
            } catch (_: Exception) {
                main.post { if (!stopping) fail(R.string.glasses_hotspot_failed) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun hotspotCredentials(hotspot: WifiManager.LocalOnlyHotspotReservation,
                                   listener: GlassesHotspotRelay): HotspotOffer.Hotspot {
        if (Build.VERSION.SDK_INT >= 30) {
            val config = hotspot.softApConfiguration
            require(config.securityType in setOf(SoftApConfiguration.SECURITY_TYPE_WPA2_PSK,
                SoftApConfiguration.SECURITY_TYPE_WPA3_SAE_TRANSITION, SoftApConfiguration.SECURITY_TYPE_WPA3_SAE))
            return HotspotOffer.Hotspot(requireNotNull(config.ssid), requireNotNull(config.passphrase),
                config.securityType == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE, listener.port, listener.pin)
        }
        val config = requireNotNull(hotspot.wifiConfiguration)
        return HotspotOffer.Hotspot(config.SSID.removeSurrounding("\""), config.preSharedKey.removeSurrounding("\""),
            false, listener.port, listener.pin)
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.glasses_hotspot_active), NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.market_icon)
            .setContentTitle(getString(R.string.glasses_hotspot_active)).setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.glasses_hotspot_stop), stop).build())
            .build()
    }

    private fun fail(message: Int) {
        if (stopping) return
        stopping = true
        mutableState.value = State.Failed(message)
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        main.removeCallbacksAndMessages(null)
        relay?.close()
        reservation?.close()
        relayThread.shutdown()
        if (mutableState.value !is State.Failed) mutableState.value = State.Off
        super.onDestroy()
    }

    companion object {
        private const val OFFER_MS = 5 * 60_000L
        private const val CHANNEL = "market_glasses_link"
        private const val NOTIFICATION = 38
        private const val STOP = "dev.marketvision.app.STOP_GLASSES_HOTSPOT"
        private const val APPLY_CONTEXT = "dev.marketvision.app.APPLY_GLASSES_CONTEXT"
        private val mutableState = MutableStateFlow<State>(State.Off)
        val state = mutableState.asStateFlow()

        fun start(context: Context, city: String, language: String) {
            ContextCompat.startForegroundService(context, Intent(context, GlassesHotspotService::class.java)
                .putExtra("city", city).putExtra("language", language))
        }

        fun updateContext(context: Context, city: String, language: String) {
            val current = state.value
            if (current is State.Connected || current is State.Scan || current == State.Starting) {
                context.startService(Intent(context, GlassesHotspotService::class.java).setAction(APPLY_CONTEXT)
                    .putExtra("city", city).putExtra("language", language))
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GlassesHotspotService::class.java))
        }
    }
}

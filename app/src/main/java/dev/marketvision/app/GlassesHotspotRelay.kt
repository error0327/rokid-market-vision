package dev.marketvision.app

import android.content.SharedPreferences
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import dev.marketvision.link.HotspotOffer
import dev.marketvision.link.LocalPairing
import dev.marketvision.link.RelayProtocol
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

internal class GlassesHotspotRelay(
    private val api: MarketApi,
    private val preferences: SharedPreferences,
    city: String,
    language: String,
    private val history: RecognitionHistory,
    private val code: String,
    private val expiresAt: Long,
    private val onPaired: () -> Unit,
    private val onPricesAvailable: (Boolean) -> Unit,
    private val onDisconnected: () -> Unit,
    private val onActivity: () -> Unit,
) : AutoCloseable {
    private data class UpstreamSession(val glasses: String, val phone: String)

    private val grant = LocalPairing(code, HotspotOffer.encodeBytes(ByteArray(32).also(SecureRandom()::nextBytes)), expiresAt)
    private val upstreamLock = Any()
    private val workers = ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS, SynchronousQueue())
    private val previousToRevoke = AtomicReference<String?>()
    private val shoppingContext = AtomicReference(city to language)
    private var upstream: UpstreamSession? = null
    private var nextUpstreamAttempt = 0L
    @Volatile private var disconnected = false
    @Volatile private var closed = false
    private val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val pin: String
    private val server: SSLServerSocket
    val port: Int get() = server.localPort
    val paired: Boolean get() = synchronized(grant) { grant.confirmed() }

    init {
        val alias = "market_vision_hotspot_tls"
        if (!keys.containsAlias(alias)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    // Conscrypt passes an already hashed TLS transcript to the Keystore signer.
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                    .build())
            }.generateKeyPair()
        }
        pin = HotspotOffer.encodeBytes(MessageDigest.getInstance("SHA-256").digest(keys.getCertificate(alias).encoded))
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, null) }
        val tls = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        server = tls.serverSocketFactory.createServerSocket(0, 4) as SSLServerSocket
        server.enabledProtocols = arrayOf("TLSv1.3", "TLSv1.2").filter { it in server.supportedProtocols }.toTypedArray()
    }

    fun serve() {
        while (!closed) {
            val socket = server.accept()
            try {
                workers.execute {
                    socket.use {
                        try {
                            it.soTimeout = 4_000
                            val request = RelayProtocol.Request.read(it.getInputStream())
                            val response = handle(request)
                            response.write(it.getOutputStream())
                            if (request.method() == "DELETE" && response.status() == 204) onDisconnected()
                        } catch (_: IOException) {
                            // A dropped peer may reconnect with its existing credential.
                        } finally {
                            previousToRevoke.getAndSet(null)?.let { previous ->
                                runCatching { api.disconnectGlasses(previous) }
                            }
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                socket.close()
            }
        }
    }

    private fun handle(request: RelayProtocol.Request): RelayProtocol.Response = try {
        when {
            closed || disconnected -> RelayProtocol.Response(503, "")
            request.pairing() -> pair(request.token())
            request.wearable() -> relay(request)
            else -> RelayProtocol.Response(400, "")
        }
    } catch (error: MarketHttpError) {
        onPricesAvailable(false)
        RelayProtocol.Response(if (error.status == 429) 429 else 502, "")
    } catch (_: IOException) {
        onPricesAvailable(false)
        RelayProtocol.Response(502, "")
    } catch (_: JSONException) {
        onPricesAvailable(false)
        RelayProtocol.Response(502, "")
    }

    private fun pair(supplied: String): RelayProtocol.Response = synchronized(grant) {
        val token = grant.redeem(supplied, SystemClock.elapsedRealtime())
            ?: return@synchronized RelayProtocol.Response(401, "")
        RelayProtocol.Response(200, JSONObject().put("token", token).toString())
    }

    private fun relay(request: RelayProtocol.Request): RelayProtocol.Response {
        if (request.method() == "GET" && request.path() == "/session") {
            synchronized(grant) {
                val wasConfirmed = grant.confirmed()
                if (!grant.confirm(request.token(), SystemClock.elapsedRealtime())) return RelayProtocol.Response(401, "")
                if (!wasConfirmed) onPaired()
            }
            return RelayProtocol.Response(200, """{"paired":true}""")
        }
        if (!synchronized(grant) { grant.authorizes(request.token()) }) return RelayProtocol.Response(401, "")
        if (request.method() == "POST" && request.path() == "/activity") {
            val rows = JSONObject(request.body()).getJSONArray("events")
            if (rows.length() > 6) return RelayProtocol.Response(400, "")
            val events = RecognitionEntry.readAll(rows)
            if (events.size != rows.length()) return RelayProtocol.Response(400, "")
            history.merge(events)
            history.seen(System.currentTimeMillis())
            onActivity()
            return RelayProtocol.Response(204, "")
        }
        if (request.method() == "DELETE") {
            disconnected = true
            synchronized(upstreamLock) {
                upstream?.let { session ->
                    if (preferences.getString("token", null) == session.phone) preferences.edit { remove("token") }
                    previousToRevoke.set(session.phone)
                }
            }
            return RelayProtocol.Response(204, "")
        }
        val session = upstreamSession() ?: return RelayProtocol.Response(503, "")
        val response = api.relayGlasses(RelayProtocol.Request(request.method(), request.path(), session.glasses, request.body()))
        if (response.status() == 401) {
            synchronized(upstreamLock) {
                if (upstream == session) {
                    upstream = null
                    nextUpstreamAttempt = 0L
                }
            }
            onPricesAvailable(false)
            return RelayProtocol.Response(503, "")
        }
        onPricesAvailable(response.status() < 500)
        return response
    }

    private fun upstreamSession(): UpstreamSession? = synchronized(upstreamLock) {
        if (closed || disconnected) return@synchronized null
        upstream?.let { return@synchronized it }
        val now = SystemClock.elapsedRealtime()
        if (now < nextUpstreamAttempt) return@synchronized null
        nextUpstreamAttempt = now + 10_000
        val offer = api.startGlassesPairing()
        val glasses = offer.getString("token")
        if (!RelayProtocol.credential(glasses)) throw IOException("Invalid market session")
        val previous = preferences.getString("token", null)
        val (city, language) = shoppingContext.get()
        val phone = api.claimGlasses(offer.getString("code"), city, language, null)
        if (closed || disconnected) {
            runCatching { api.disconnectGlasses(phone) }
            return@synchronized null
        }
        preferences.edit { putString("token", phone) }
        previousToRevoke.set(previous)
        UpstreamSession(glasses, phone).also { upstream = it }
    }

    fun updateContext(city: String, language: String) {
        shoppingContext.set(city to language)
    }

    override fun close() {
        closed = true
        runCatching { server.close() }
        workers.shutdown()
    }

}

package dev.marketvision.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rokid.cxr.link.CXRLink
import com.rokid.cxr.link.callbacks.ICXRLinkCbk
import com.rokid.cxr.link.callbacks.IGlassAppCbk
import com.rokid.cxr.link.utils.CxrDefs
import com.rokid.cxr.link.utils.GlassInfo
import com.rokid.sprite.aiapp.externalapp.auth.AuthResult
import com.rokid.sprite.aiapp.externalapp.auth.AuthorizationHelper
import com.rokid.sprite.aiapp.externalapp.auth.GlassPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

internal const val ROKID_AUTH_REQUEST = 5204
internal const val ROKID_APK_ASSET = "market-vision-rv101.apk"
private const val GLASSES_PACKAGE = "dev.marketvision.glassesprobe"
private const val GLASSES_HOME = "$GLASSES_PACKAGE.CalibrationActivity"
private const val GLASSES_SETUP = "$GLASSES_PACKAGE.RokidSetupEntryActivity"
private const val GLASSES_MIN_VERSION = 6L
private const val INSTALL_LOG = "MarketRokidInstall"

@RequiresApi(31)
internal class RokidInstaller(private val app: Application) : AndroidViewModel(app) {
    enum class Action { INSTALL, OPEN }
    data class State(
        val message: Int = 0,
        val busy: Boolean = false,
        val reauthorize: Boolean = false,
    )

    private enum class Stage { AUTH, PREPARE, CONNECT, UPLOAD, QUERY, OPEN }

    private val preferences = app.getSharedPreferences("rokid_install", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private var lastAction = Action.INSTALL
    private var stage: Stage? = null
    private var link: CXRLink? = null
    private var apk: File? = null
    private var deadline: Runnable? = null
    private var serviceReady = false
    private var glassesReady = false
    private var installedThisTime = false

    fun begin(activity: Activity, action: Action) {
        if (stage != null) return
        lastAction = action
        closeLink()
        if (action == Action.INSTALL && app.getSystemService(WifiManager::class.java)?.isWifiEnabled != true) {
            mutableState.value = State(R.string.rokid_install_wifi)
            return
        }
        try {
            if (!AuthorizationHelper.isRequiredHiRokidInstalled(activity) &&
                !AuthorizationHelper.isRequiredRokidAppInstalled(activity)) {
                mutableState.value = State(R.string.rokid_install_hi_required)
                return
            }
            // Let Rokid restore the approval and its host context together, including after a phone app update.
            preferences.edit().remove("authorization").apply()
            advance(Stage.AUTH, R.string.rokid_install_authorize, 90_000)
            val previousApproval = AuthorizationHelper.requestAuthorization(
                activity, arrayOf(GlassPermission.DEVICE_MANAGE), ROKID_AUTH_REQUEST,
            )
            if (previousApproval != null) authorized(previousApproval.first, previousApproval.second)
        } catch (_: RuntimeException) {
            finish(R.string.rokid_install_auth_failed, reauthorize = true)
        }
    }

    fun authorizeAgain(activity: Activity) = begin(activity, lastAction)

    fun authorized(resultCode: Int, data: Intent?) {
        if (stage != Stage.AUTH) return
        val token = runCatching { AuthorizationHelper.parseAuthorizationResult(resultCode, data) }
            .getOrNull().let { (it as? AuthResult.AuthSuccess)?.token }
        if (token.isNullOrBlank()) {
            finish(R.string.rokid_install_auth_failed, reauthorize = true)
            return
        }
        prepare(token)
    }

    private fun prepare(token: String) {
        if (lastAction == Action.OPEN) {
            connect(token)
            return
        }
        advance(Stage.PREPARE, R.string.rokid_install_preparing)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val file = File.createTempFile("market-vision-rv101-", ".apk", app.cacheDir)
                try {
                    app.assets.open(ROKID_APK_ASSET).use { source ->
                        file.outputStream().use { target -> source.copyTo(target) }
                    }
                    @Suppress("DEPRECATION")
                    val info = app.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)
                    require(info != null && info.packageName == GLASSES_PACKAGE &&
                        info.longVersionCode >= GLASSES_MIN_VERSION && info.signingInfo?.apkContentsSigners?.isNotEmpty() == true)
                    ensureActive()
                    if (!handler.post {
                        if (stage == Stage.PREPARE) {
                            apk = file
                            connect(token)
                        } else {
                            file.delete()
                        }
                    }) file.delete()
                } catch (error: Exception) {
                    file.delete()
                    throw error
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                handler.post { if (stage == Stage.PREPARE) finish(R.string.rokid_install_missing_apk) }
            }
        }
    }

    private fun connect(token: String, retryAllowed: Boolean = true) {
        advance(Stage.CONNECT, R.string.rokid_install_connecting, 25_000)
        serviceReady = false
        glassesReady = false
        installedThisTime = false
        try {
            val current = CXRLink(app)
            link = current
            val settings = CxrDefs.CXRSession(CxrDefs.CXRSessionType.CUSTOMAPP, GLASSES_PACKAGE)
            current.configCXRSession(settings)
            current.setCXRLinkCbk(object : ICXRLinkCbk {
                override fun onCXRLConnected(isConnected: Boolean) = deliver(current) {
                    Log.d(INSTALL_LOG, "Rokid service connected=$isConnected")
                    serviceReady = isConnected
                    if (!isConnected) {
                        if (stage == Stage.CONNECT) retryConnection(token, retryAllowed)
                        else finish(R.string.rokid_install_link_lost, reauthorize = true)
                    } else {
                        glassesReady = glassesReady || runCatching { current.isGlassBtConnected() }.getOrDefault(false)
                        beginTransferWhenReady(current)
                    }
                }

                override fun onGlassBtConnected(isConnected: Boolean) = deliver(current) {
                    Log.d(INSTALL_LOG, "Glasses Bluetooth connected=$isConnected")
                    glassesReady = isConnected
                    if (isConnected) beginTransferWhenReady(current)
                }

                override fun onGlassDeviceInfo(deviceInfo: GlassInfo) {}
                override fun onGlassWearingStatus(wearing: Boolean) {}
                override fun onGlassAiAssistStart() {}
                override fun onGlassAiAssistStop() {}
                override fun onGlassAiInterrupt(interruptWake: Boolean) {}
                override fun onGlassLauncherResume() {}
            })
            val bindingRequested = current.connect(token)
            Log.d(INSTALL_LOG, "Rokid binding requested=$bindingRequested")
            if (!bindingRequested) retryConnection(token, retryAllowed)
        } catch (error: RuntimeException) {
            Log.d(INSTALL_LOG, "Rokid binding error: ${error.javaClass.simpleName}")
            retryConnection(token, retryAllowed)
        }
    }

    private fun retryConnection(token: String, retryAllowed: Boolean) {
        if (!retryAllowed) {
            finish(R.string.rokid_install_link_failed, reauthorize = true)
            return
        }
        closeLink()
        advance(Stage.CONNECT, R.string.rokid_install_retrying)
        deadline = Runnable { connect(token, retryAllowed = false) }
            .also { handler.postDelayed(it, 1_000) }
    }

    private fun beginTransferWhenReady(current: CXRLink) {
        if (stage != Stage.CONNECT || !serviceReady || !glassesReady) return
        val callback = object : IGlassAppCbk {
            override fun onInstallAppResult(success: Boolean) = deliver(current) {
                if (stage != Stage.UPLOAD) return@deliver
                Log.d(INSTALL_LOG, "Glasses installation confirmed=$success")
                if (!success) {
                    finish(R.string.rokid_install_failed)
                } else {
                    installedThisTime = true
                    query(current, this)
                }
            }

            override fun onQueryAppResult(installed: Boolean) = deliver(current) {
                if (stage != Stage.QUERY) return@deliver
                if (!installed) {
                    finish(if (installedThisTime) R.string.rokid_install_failed else R.string.rokid_install_app_missing)
                } else {
                    advance(Stage.OPEN, R.string.rokid_install_opening, 20_000)
                    val entry = if (installedThisTime) GLASSES_SETUP else GLASSES_HOME
                    vendorCall(if (installedThisTime) R.string.rokid_install_open_failed else R.string.rokid_open_failed) {
                        current.appStart(entry, this)
                    }
                }
            }

            override fun onOpenAppResult(success: Boolean) = deliver(current) {
                if (stage != Stage.OPEN) return@deliver
                if (success) {
                    val complete = when {
                        !installedThisTime -> R.string.rokid_open_finished
                        !BuildConfig.API_URL.startsWith("https://") -> R.string.rokid_install_finished_offline
                        else -> R.string.rokid_install_finished
                    }
                    finish(complete, keepLink = true)
                } else {
                    finish(if (installedThisTime) R.string.rokid_install_open_failed else R.string.rokid_open_failed)
                }
            }

            override fun onUnInstallAppResult(success: Boolean) {}
            override fun onStopAppResult(success: Boolean) {}
            override fun onGlassAppResume(resumed: Boolean) {}
        }
        if (lastAction == Action.INSTALL) {
            val payload = apk ?: return finish(R.string.rokid_install_missing_apk)
            advance(Stage.UPLOAD, R.string.rokid_install_uploading, 120_000)
            Log.d(INSTALL_LOG, "Sending bundled glasses APK")
            vendorCall(R.string.rokid_install_failed) { current.appUploadAndInstall(payload.absolutePath, callback) }
        } else {
            query(current, callback)
        }
    }

    private fun query(current: CXRLink, callback: IGlassAppCbk) {
        advance(Stage.QUERY, R.string.rokid_install_checking, 20_000)
        vendorCall(R.string.rokid_install_link_failed) { current.appIsInstalled(callback) }
    }

    private fun vendorCall(error: Int, request: () -> Unit) {
        try {
            request()
        } catch (_: RuntimeException) {
            finish(error)
        }
    }

    private fun deliver(current: CXRLink, action: () -> Unit) {
        handler.post { if (link === current && stage != null) action() }
    }

    private fun advance(next: Stage, message: Int, timeoutMs: Long = 0) {
        clearDeadline()
        stage = next
        mutableState.value = State(message, busy = true)
        if (timeoutMs > 0) {
            deadline = Runnable {
                val failure = when (next) {
                    Stage.AUTH -> R.string.rokid_install_auth_failed
                    Stage.CONNECT -> if (serviceReady) R.string.rokid_install_glasses_unreachable
                        else R.string.rokid_install_link_failed
                    Stage.OPEN -> if (installedThisTime) R.string.rokid_install_open_failed else R.string.rokid_open_failed
                    else -> R.string.rokid_install_timeout
                }
                finish(failure, reauthorize = next == Stage.AUTH || next == Stage.CONNECT)
            }.also { handler.postDelayed(it, timeoutMs) }
        }
    }

    private fun finish(message: Int, reauthorize: Boolean = false, keepLink: Boolean = false) {
        clearDeadline()
        stage = null
        if (!keepLink) closeLink()
        apk?.delete()
        apk = null
        mutableState.value = State(message, reauthorize = reauthorize)
    }

    private fun clearDeadline() {
        deadline?.let(handler::removeCallbacks)
        deadline = null
    }

    private fun closeLink() {
        val current = link
        link = null
        runCatching { current?.disconnect() }
    }

    override fun onCleared() {
        stage = null
        clearDeadline()
        closeLink()
        apk?.delete()
        apk = null
    }
}

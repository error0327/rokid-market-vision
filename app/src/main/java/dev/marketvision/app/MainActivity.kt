package dev.marketvision.app

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import java.util.Locale

internal val Laser = Color(0xFF82FFA8)
internal val Soft = Color(0xFFA1BCAB)
internal val Ink = Color(0xFF070F0B)
internal val Panel = Color(0xFF0C1B12)
internal val Line = Color(0xFF294E37)

class MainActivity : ComponentActivity() {
    private val rokidInstaller by viewModels<RokidInstaller>()

    override fun attachBaseContext(base: Context) {
        val selected = base.getSharedPreferences("market_preferences", Context.MODE_PRIVATE)
            .getString("companion_language", null)
        val localized = if (selected.isNullOrBlank()) base else base.createConfigurationContext(
            Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(selected)) }
        )
        super.attachBaseContext(localized)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = android.graphics.Color.TRANSPARENT
        val bar = SystemBarStyle.light(clear, android.graphics.Color.WHITE)
        enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
        setContent {
            MaterialTheme(colorScheme = CompanionColors) {
                CompanionScreen(this, if (Build.VERSION.SDK_INT >= 31) rokidInstaller else null)
            }
        }
    }

    @Deprecated("Rokid CXR-L chooses the authorization request code")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ROKID_AUTH_REQUEST && Build.VERSION.SDK_INT >= 31) {
            rokidInstaller.authorized(resultCode, data)
        }
    }
}

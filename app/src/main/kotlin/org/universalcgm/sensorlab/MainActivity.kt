package org.universalcgm.sensorlab

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.universalcgm.core.ui.UniversalCgmTheme
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val container: AppContainer
        get() = (application as UniversalCgmApplication).container

    /**
     * The in-app language (owner request 2026-11-26): the persisted choice is applied to
     * the activity's configuration BEFORE any resource resolution, so every string in the
     * app (including Compose stringResource) follows it.
     */
    override fun attachBaseContext(base: Context) {
        // attachBaseContext runs before `application` is attached — read the prefs
        // directly from the base context. Only override when the stored choice differs
        // from the base configuration (Robolectric's qualifiers stay intact otherwise).
        val tag = org.universalcgm.core.database.currentLanguage(base)
        val baseLang = base.resources.configuration.locales[0]?.language ?: ""
        if (tag != baseLang) {
            val locale = Locale.forLanguageTag(tag)
            Locale.setDefault(locale)
            val config = android.content.res.Configuration(base.resources.configuration)
            config.setLocale(locale)
            super.attachBaseContext(base.createConfigurationContext(config))
        } else {
            super.attachBaseContext(base)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        routeFrom(intent)
        setContent {
            UniversalCgmTheme {
                UniversalCgmApp(container, BuildConfig.VERSION_NAME)
            }
        }
    }

    /** A plan reminder tap (singleTop: an open app gets it here). */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        routeFrom(intent)
    }

    private fun routeFrom(intent: android.content.Intent?) {
        intent?.getStringExtra(PlanReminderScheduler.EXTRA_OPEN_ROUTE)?.let { container.pendingRoute.value = it }
    }

    override fun onResume() {
        super.onResume()
        container.nfc.onResume(this)
        // Ottai research NFC reader (research builds; no-op in standard).
        FlavorBle.onNfcResume(this)
    }

    override fun onPause() {
        // NFC reader mode must be released before the activity leaves the foreground.
        FlavorBle.onNfcPause(this)
        container.nfc.onPause(this)
        super.onPause()
    }
}

package org.universalcgm.sensorlab

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.universalcgm.core.ui.UniversalCgmTheme

class MainActivity : ComponentActivity() {
    private val container: AppContainer
        get() = (application as UniversalCgmApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            UniversalCgmTheme {
                UniversalCgmApp(container, BuildConfig.VERSION_NAME)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        container.nfc.onResume(this)
    }

    override fun onPause() {
        // NFC reader mode must be released before the activity leaves the foreground.
        container.nfc.onPause(this)
        super.onPause()
    }
}

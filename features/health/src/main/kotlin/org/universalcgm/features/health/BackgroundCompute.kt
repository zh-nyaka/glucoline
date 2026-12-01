package org.universalcgm.features.health

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A computed value; null in [rememberInBackground] = not computed yet (a null RESULT is `Ready(null)`). */
internal class Ready<T>(val value: T)

/**
 * Heavy work off the main thread (owner report 2026-12-01: «подвисает при вводе данных в
 * калькулятор» — the strategy ran hundreds of forecasts on every keystroke, in the UI
 * thread). Recomputes [debounceMs] after the last change of [keys] — fast typing triggers
 * one computation, not one per digit — and keeps showing the previous result meanwhile.
 */
@Composable
internal fun <T> rememberInBackground(vararg keys: Any?, debounceMs: Long = 250, compute: () -> T): Ready<T>? {
    var result by remember { mutableStateOf<Ready<T>?>(null) }
    val latest by rememberUpdatedState(compute)
    LaunchedEffect(*keys) {
        // The first result comes at once; only changes after it are debounced.
        if (result != null) delay(debounceMs)
        result = Ready(withContext(Dispatchers.Default) { latest() })
    }
    return result
}

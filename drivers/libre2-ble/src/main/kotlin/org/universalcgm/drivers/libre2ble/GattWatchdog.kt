package org.universalcgm.drivers.libre2ble

import android.os.Handler
import android.os.Looper

/**
 * The GATT watchdog: some OEM stacks wedge silently — no callback at all, no error, no
 * disconnect. Without a watchdog the stream hangs forever holding a dead GATT object
 * (seen in the owner's log 2026-11-25). Every GATT callback feeds [pat]; when nothing
 * arrives for [TIMEOUT_MILLIS], [onWedged] fires (CLOSED "watchdog" → the flow restarts
 * through the driver's reconnect loop).
 */
internal class GattWatchdog(
    private val onWedged: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val wedged = Runnable { onWedged() }

    /** (Re)starts the timer; called from every GATT callback. */
    fun pat() {
        main.removeCallbacks(wedged)
        main.postDelayed(wedged, TIMEOUT_MILLIS)
    }

    /** Stops the timer (awaitClose). */
    fun stop() {
        main.removeCallbacks(wedged)
    }

    private companion object {
        /** No GATT callback for this long → the stack wedged; restart the connection cycle. */
        const val TIMEOUT_MILLIS = 90_000L
    }
}

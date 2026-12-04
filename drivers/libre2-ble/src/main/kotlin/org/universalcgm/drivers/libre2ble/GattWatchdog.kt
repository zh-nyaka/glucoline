package org.universalcgm.drivers.libre2ble

import android.os.Handler
import android.os.Looper

/**
 * The GATT watchdog: some OEM stacks wedge silently — no callback at all, no error, no
 * disconnect. Without a watchdog the stream hangs forever holding a dead GATT object
 * (seen in the owner's log 2026-11-25). Every GATT callback feeds [pat]; when nothing
 * arrives for [TIMEOUT_MILLIS], [onWedged] fires with "watchdog" (CLOSED → the flow
 * restarts through the driver's reconnect loop).
 *
 * A background (autoConnect) connection legitimately produces no callback until the
 * sensor shows up, so it is bounded by the much longer [waitForConnection] instead
 * ("connect_wait_timeout").
 */
internal class GattWatchdog(
    private val onWedged: (detail: String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val wedged = Runnable { onWedged("watchdog") }
    private val waitExpired = Runnable { onWedged("connect_wait_timeout") }

    /** (Re)starts the short timer; called from every GATT callback. */
    fun pat() {
        main.removeCallbacks(waitExpired)
        main.removeCallbacks(wedged)
        main.postDelayed(wedged, TIMEOUT_MILLIS)
    }

    /** A background connect is pending: allow [CONNECT_WAIT_MILLIS] of silence. */
    fun waitForConnection() {
        main.removeCallbacks(wedged)
        main.removeCallbacks(waitExpired)
        main.postDelayed(waitExpired, CONNECT_WAIT_MILLIS)
    }

    /** Stops the timers (awaitClose). */
    fun stop() {
        main.removeCallbacks(wedged)
        main.removeCallbacks(waitExpired)
    }

    private companion object {
        /** No GATT callback for this long → the stack wedged; restart the connection cycle. */
        const val TIMEOUT_MILLIS = 90_000L

        /**
         * A pending background connect is recycled after this long (fresh scan, fresh GATT
         * object) in case the stack lost it; the sensor normally reconnects far sooner.
         */
        const val CONNECT_WAIT_MILLIS = 10 * 60_000L
    }
}

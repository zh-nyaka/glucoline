package org.universalcgm.sensorlab

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import org.universalcgm.drivers.libre2ble.Libre2StreamEvent

/**
 * The reconnect RTC alarm (owner report 2026-12-13): overnight the phone's deep sleep
 * froze the reconnect loop's own timers — even with the hunt wake lock held — and the
 * stream came back only when the user woke the phone (gaps of 100–250 minutes). An
 * AlarmManager RTC_WAKEUP fires from ANY sleep state, unaffected by OEM power
 * management for a running foreground service; each fire nudges the loop (the same
 * interrupt an NFC tap uses) and re-arms itself while the stream is down, stopping on
 * its own once frames flow.
 */
internal object ReconnectAlarm {
    /** 10 minutes between wake-ups — each costs a 20-second scan, not a whole CPU hour. */
    private const val INTERVAL_MS = 10 * 60_000L

    private fun pending(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ReconnectAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Arms the next wake-up (idempotent — one alarm at a time). */
    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        try {
            am.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + INTERVAL_MS,
                pending(context),
            )
        } catch (_: SecurityException) {
            // setExact refused (some OEMs): the inexact fallback still wakes within ~15 min.
            try {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + INTERVAL_MS, pending(context))
            } catch (_: RuntimeException) {
            }
        } catch (_: RuntimeException) {
        }
    }

    fun cancel(context: Context) {
        try {
            context.getSystemService(AlarmManager::class.java)?.cancel(pending(context))
        } catch (_: RuntimeException) {
        }
    }
}

class ReconnectAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? UniversalCgmApplication ?: return
        val driver = FlavorBle.driver(app.container)
        driver.nudgeReconnect()
        // Streaming → the chain stops (the per-minute frames keep the phone awake on
        // their own). Still down → check again in 10 minutes.
        if (driver.streamStatus.value.phase != Libre2StreamEvent.Phase.STREAMING) {
            ReconnectAlarm.schedule(context)
        }
    }
}

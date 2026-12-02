package org.universalcgm.sensorlab

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity

/**
 * Stops a ringing alarm (owner request 2026-11-30). Deliberately a BroadcastReceiver, not a
 * service start (Juggluco's DeleteReceiver pattern): a broadcast fires reliably from a
 * locked screen — swiping the notification, tapping it, or pressing its «Отключить сигнал»
 * button — while starting a service from a backgrounded app is restricted on Android 12+.
 *
 * EVERY user action routes here: content tap (autoCancel), notification swipe (deleteIntent)
 * and the action button. The alarm then stays quiet until the values are out of range again
 * (the engine re-arms and re-raises) — a deliberate 15-minute snooze-by-dismissal, like
 * Juggluco's stop button.
 */
class AlarmAckReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Libre2StreamService.ACTION_ALARM_ACK) return
        AlarmRinger.stopAll()
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NotificationChannels.ALARM_NOTIFICATION_ID)
        manager.cancel(NotificationChannels.SIGNAL_LOSS_NOTIFICATION_ID)
        // "via" keeps the diagnostic report able to answer HOW the alarm was dismissed.
        val app = context.applicationContext
        if (app is UniversalCgmApplication) {
            // The reaction counts for the quiet rule (owner 2026-12-01): an answered alarm whose
            // treatment is recorded and whose forecast settles needn't repeat.
            AlarmQuietGate.onAcknowledged(
                app.container.clock.instant(),
                runCatching { FlavorBle.driver(app.container).streamStatus.value.currentEstimateMgDl }.getOrNull(),
            )
            app.container.diagnosticLog.record(
                DiagnosticEvent(
                    app.container.clock.instant(),
                    DiagnosticCategory.BLE,
                    DiagnosticSeverity.INFO,
                    "ble.alarm_acknowledged",
                    mapOf("via" to (intent.getStringExtra(Libre2StreamService.EXTRA_ACK_VIA) ?: "notification")),
                ),
            )
        }
    }
}

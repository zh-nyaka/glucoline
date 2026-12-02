package org.universalcgm.sensorlab

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.drivers.libre2ble.AlarmEngine
import org.universalcgm.drivers.libre2ble.Libre2BleDriver
import java.time.Instant

/**
 * Posts the glucose alarm notifications and owns the ringing lifecycle (owner request
 * 2026-11-30: «прям как будильник»). LOW and HIGH ring identically — the melody loops and
 * the strong vibration repeats (via [AlarmRinger]) until the user dismisses the
 * notification (tap / swipe / «Отключить сигнал», all working from the locked screen) or
 * the values are back in range for [AlarmEngine]'s re-arm delay.
 *
 * ONE builder serves every alarm notification (glucose, signal loss, the settings test) —
 * [DRY]: the dismissal intents, the category and the action button are wired once.
 */
internal class GlucoseAlarmNotifications(
    private val context: Context,
    private val driver: () -> Libre2BleDriver,
    private val displayUnit: () -> GlucoseUnit,
    private val clock: () -> Instant,
    private val log: (DiagnosticEvent) -> Unit,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val icons = GlucoseNotificationIcon(displayUnit)

    /** Dispatches one engine event: raised/refired re-post, re-armed clears the alarm. */
    fun onAlarmEvent(event: AlarmEngine.AlarmEvent) {
        when (event) {
            is AlarmEngine.AlarmEvent.ReArmed -> {
                AlarmQuietGate.clear()
                manager.cancel(NotificationChannels.ALARM_NOTIFICATION_ID)
                AlarmRinger.stop(NotificationChannels.KIND_LOW)
                AlarmRinger.stop(NotificationChannels.KIND_HIGH)
                logAlarm("ble.alarm_stopped_in_range", DiagnosticSeverity.INFO, mapOf("value_mgdl" to event.valueMgDl.toInt().toString()))
            }
            is AlarmEngine.AlarmEvent.Raised -> {
                AlarmQuietGate.onRaised(event.kind, event.valueMgDl, event.at)
                postGlucoseAlarm(kindOf(event.kind), event.valueMgDl, refired = false)
            }
            is AlarmEngine.AlarmEvent.Refired ->
                postGlucoseAlarm(kindOf(event.kind), event.valueMgDl, refired = true)
        }
    }

    /** The glucose threshold alarm: heads-up + looping ring + «Отключить сигнал» action. */
    fun postGlucoseAlarm(kind: String, valueMgDl: Double, refired: Boolean) {
        val titleRes = if (kind == NotificationChannels.KIND_LOW) R.string.ble_alarm_low_title else R.string.ble_alarm_high_title
        val provisionalSuffix = if (driver().streamStatus.value.estimateProvisional) {
            context.getString(R.string.ble_alarm_provisional)
        } else {
            ""
        }
        // Owner rule (2026-11-25): every displayed value follows the app unit.
        val alarmValue = GlucoseFormat.value(valueMgDl, displayUnit())
        val notification = alarmBuilder(kind)
            // The clock slot always shows the VALUE (owner request 2026-11-25), even during
            // an alarm — the number is the icon, like Juggluco does.
            .setSmallIcon(icons.icon(alarmValue))
            .setContentTitle(context.getString(titleRes))
            .setContentText(
                context.getString(
                    R.string.ble_alarm_text,
                    alarmValue,
                    GlucoseTexts.unitSuffix(context, displayUnit()),
                ) + provisionalSuffix,
            )
            .build()
        manager.notify(NotificationChannels.ALARM_NOTIFICATION_ID, notification)
        // The ringing itself: looping melody + repeating strong vibration, owned by the
        // app (Juggluco's recipe), not by the notification channel.
        AlarmRinger.start(context, AlarmRinger.soundUri(context, kind), kind)
        logAlarm(
            if (refired) "ble.alarm_refired" else "ble.alarm_raised",
            DiagnosticSeverity.WARNING,
            mapOf(
                "kind" to kind,
                "value_mgdl" to valueMgDl.toInt().toString(),
                "melody" to (if (AlarmRinger.soundUri(context, kind) == null) "vibration_only" else "alarm_stream"),
            ),
        )
    }

    /** Insistent signal-loss alarm on its own channel/melody (owner request 2026-11-26). */
    fun postSignalLossAlarm(lastFrame: Instant?) {
        val notification = alarmBuilder(NotificationChannels.KIND_LOSS)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(context.getString(R.string.ble_alarm_loss_title))
            .setContentText(
                context.getString(R.string.ble_alarm_loss_text) +
                    (lastFrame?.let { " (" + TimeFormat.time(it) + ")" } ?: ""),
            )
            .build()
        manager.notify(NotificationChannels.SIGNAL_LOSS_NOTIFICATION_ID, notification)
        // Opt-in alarm, but when enabled it rings like the glucose ones.
        AlarmRinger.start(context, AlarmRinger.soundUri(context, NotificationChannels.KIND_LOSS), NotificationChannels.KIND_LOSS)
    }

    /** Fresh data arrived: the loss alarm stops ringing on its own. */
    fun cancelSignalLoss() {
        manager.cancel(NotificationChannels.SIGNAL_LOSS_NOTIFICATION_ID)
        AlarmRinger.stop(NotificationChannels.KIND_LOSS)
    }

    private fun alarmBuilder(kind: String): Notification.Builder {
        val dismissLabel = context.getString(R.string.ble_alarm_dismiss)
        return Notification.Builder(context, NotificationChannels.alarmChannelId(kind))
            .setCategory(Notification.CATEGORY_ALARM)
            .setPriority(Notification.PRIORITY_MAX)
            .setContentIntent(acknowledgeIntent(1, "notification_tap"))
            // Swipe = dismissal (owner request 2026-11-30: «смахнуть на заблокированном
            // экране тоже считается»).
            .setDeleteIntent(acknowledgeIntent(3, "notification_swipe"))
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_media_pause, dismissLabel, acknowledgeIntent(4, "action_button"))
    }

    /**
     * Dismissal pending intent: a BROADCAST (Juggluco's DeleteReceiver pattern), not a
     * service start — starting services from the background is restricted on Android 12+,
     * and a notification tapped on a locked screen is exactly that.
     */
    private fun acknowledgeIntent(requestCode: Int, via: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(context, AlarmAckReceiver::class.java)
            .setAction(Libre2StreamService.ACTION_ALARM_ACK)
            .putExtra(Libre2StreamService.EXTRA_ACK_VIA, via),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun logAlarm(code: String, severity: DiagnosticSeverity, details: Map<String, String>) {
        log(
            DiagnosticEvent(
                clock(),
                DiagnosticCategory.BLE,
                severity,
                code,
                details,
            ),
        )
    }

    private fun kindOf(kind: AlarmEngine.AlarmKind) =
        if (kind == AlarmEngine.AlarmKind.LOW) NotificationChannels.KIND_LOW else NotificationChannels.KIND_HIGH

    companion object {
        /**
         * The settings screen's «Проверить сигнал» button: a REAL alarm through the same
         * path — looping melody + repeating vibration, dismissed exactly like a live one.
         */
        fun postTestAlarm(context: Context) {
            NotificationChannels.create(context)
            val dismissLabel = context.getString(R.string.ble_alarm_dismiss)
            fun ack(requestCode: Int, via: String) = PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, AlarmAckReceiver::class.java)
                    .setAction(Libre2StreamService.ACTION_ALARM_ACK)
                    .putExtra(Libre2StreamService.EXTRA_ACK_VIA, via),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = Notification.Builder(context, NotificationChannels.alarmChannelId(NotificationChannels.KIND_LOW))
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(context.getString(R.string.ble_alarm_test_title))
                .setContentText(context.getString(R.string.ble_alarm_test_text))
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX)
                .setContentIntent(ack(1, "notification_tap"))
                .setDeleteIntent(ack(3, "notification_swipe"))
                .addAction(android.R.drawable.ic_media_pause, dismissLabel, ack(4, "action_button"))
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java)?.notify(NotificationChannels.ALARM_NOTIFICATION_ID, notification)
            AlarmRinger.start(
                context,
                AlarmRinger.soundUri(context, NotificationChannels.KIND_LOW),
                NotificationChannels.KIND_LOW,
            )
        }
    }
}

package org.universalcgm.sensorlab

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.universalcgm.features.health.PlanReminders
import java.time.Instant

/**
 * The dish-plan reminders (owner request 2026-12-01: «укол сейчас, потом ещё укол через
 * n минут» — the app has to remind about the later shot). AlarmManager wakes
 * [PlanReminderReceiver], which posts the notification; tapping it opens the calculator.
 *
 * Exact when the user allowed exact alarms, else a 5-minute window — a plan step is
 * minutes, not seconds. Alarms don't survive a reboot: [AppContainer] re-schedules the
 * stored plan whenever the app starts.
 */
class PlanReminderScheduler(private val context: Context) : PlanReminders {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    override fun schedule(id: Int, at: Instant, title: String, text: String) {
        val pending = pendingIntent(id, title, text)
        val atMs = at.toEpochMilli().coerceAtLeast(System.currentTimeMillis() + 1_000)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        if (exact) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pending)
        } else {
            alarms.setWindow(AlarmManager.RTC_WAKEUP, atMs, WINDOW_MS, pending)
        }
        ids().edit().putBoolean(id.toString(), true).apply()
    }

    override fun cancel(id: Int) {
        alarms.cancel(pendingIntent(id, "", ""))
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_TAG, id)
        ids().edit().remove(id.toString()).apply()
    }

    override fun cancelAll() {
        ids().all.keys.mapNotNull(String::toIntOrNull).forEach(::cancel)
    }

    private fun ids() = context.getSharedPreferences("plan_reminder_ids", Context.MODE_PRIVATE)

    private fun pendingIntent(id: Int, title: String, text: String): PendingIntent =
        PendingIntent.getBroadcast(
            context, id,
            Intent(context, PlanReminderReceiver::class.java)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_TEXT, text),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        const val CHANNEL_ID = "plan_reminders"
        const val NOTIFICATION_TAG = "plan"
        const val EXTRA_ID = "id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        /** MainActivity opens this route when started from a reminder. */
        const val EXTRA_OPEN_ROUTE = "open_route"
        private const val WINDOW_MS = 5 * 60_000L
    }
}

/** Posts a plan reminder; the tap opens the calculator with the plan card on top. */
class PlanReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(PlanReminderScheduler.EXTRA_ID, 0)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                PlanReminderScheduler.CHANNEL_ID,
                context.getString(R.string.plan_reminder_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        val open = PendingIntent.getActivity(
            context, id,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(PlanReminderScheduler.EXTRA_OPEN_ROUTE, "calculator"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, PlanReminderScheduler.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_plan)
            .setContentTitle(intent.getStringExtra(PlanReminderScheduler.EXTRA_TITLE))
            .setContentText(intent.getStringExtra(PlanReminderScheduler.EXTRA_TEXT))
            .setStyle(NotificationCompat.BigTextStyle().bigText(intent.getStringExtra(PlanReminderScheduler.EXTRA_TEXT)))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Denied notifications: nothing to post — the plan card still shows the step.
        if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            runCatching { NotificationManagerCompat.from(context).notify(PlanReminderScheduler.NOTIFICATION_TAG, id, notification) }
        }
    }
}

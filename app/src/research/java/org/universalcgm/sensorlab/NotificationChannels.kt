package org.universalcgm.sensorlab

import android.app.NotificationChannel
import android.app.NotificationManager

/**
 * The Libre 2 pipeline's notification channels and ids — the single registry ([DRY]: the
 * value notification, the alarms and the ack receiver all reference these).
 *
 *  - The VALUE channel follows Juggluco's exact recipe (Notify.java,
 *    createNotificationChannel): **IMPORTANCE_HIGH with the channel sound removed**. HIGH
 *    importance is what makes Android render the small icon (our glucose digits) in the
 *    STATUS BAR next to the clock — IMPORTANCE_LOW shows the shade entry only, which is
 *    exactly what the owner observed on 2026-11-26 ("в шторке значение есть, а возле часов
 *    нет"). No sound: the value updates every minute; alarms live on their own channels.
 *  - The three ALARM channels carry no sound either (2026-11-30 alarm engine v2): the
 *    melody is played by [AlarmRinger] (looping, ALARM stream, Juggluco's recipe), because
 *    channel sound differs across OEM builds — an insistent channel sound can play once
 *    and stop, which is what the owner reported. Channel importance cannot be raised in
 *    place, so the engine marker deletes the sound-carrying channels one time on upgrade.
 */
internal object NotificationChannels {
    const val VALUE_CHANNEL_ID = "libre2_stream_v2"
    private const val LEGACY_VALUE_CHANNEL_ID = "libre2_stream"

    /** The clock-digits/value notification posted by [ValueNotificationController]. */
    const val VALUE_NOTIFICATION_ID = 42

    /** The glucose threshold alarm notification. */
    const val ALARM_NOTIFICATION_ID = 43

    /** The optional signal-loss alarm notification. */
    const val SIGNAL_LOSS_NOTIFICATION_ID = 44

    const val ALARM_CHANNEL_PREFIX = "libre2_alarm_"

    fun alarmChannelId(kind: String) = ALARM_CHANNEL_PREFIX + kind

    fun create(context: android.content.Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(VALUE_CHANNEL_ID, context.getString(R.string.ble_service_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
            },
        )
        // Delete the pre-2026-11-26 LOW-importance channel (same name, no icon slot).
        manager.deleteNotificationChannel(LEGACY_VALUE_CHANNEL_ID)
        manager.deleteNotificationChannel("libre2_alarm") // pre-split alarm channel
        val prefs = ResearchPrefs.prefs(context)
        // 2026-11-30 alarm engine v2: recreate the sound-carrying channels once.
        if (prefs.getInt(ResearchPrefs.KEY_ALARM_ENGINE, 1) < 2) {
            for (kind in ALARM_KINDS) manager.deleteNotificationChannel(alarmChannelId(kind))
            prefs.edit().putInt(ResearchPrefs.KEY_ALARM_ENGINE, 2).apply()
        }
        // Owner request 2026-11-26: THREE alarm channels — low, high and signal loss — each
        // with its own melody. A channel is deleted and re-created only when its melody
        // changes (the applied marker tracks it; harmless now that channels carry no sound).
        for (kind in ALARM_KINDS) {
            val id = alarmChannelId(kind)
            val wanted = prefs.getString(ResearchPrefs.alarmSoundKey(kind), null)
            val applied = prefs.getString(ResearchPrefs.alarmSoundAppliedKey(kind), null)
            if (wanted != applied) {
                manager.deleteNotificationChannel(id)
                prefs.edit().putString(ResearchPrefs.alarmSoundAppliedKey(kind), wanted).apply()
            }
            manager.createNotificationChannel(
                NotificationChannel(id, channelName(context, kind), NotificationManager.IMPORTANCE_HIGH).apply {
                    // The one-shot channel buzz on posting; the REPEATING strong vibration
                    // is AlarmRinger's job.
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 400)
                    setSound(null, null)
                    setBypassDnd(true)
                },
            )
        }
    }

    private fun channelName(context: android.content.Context, kind: String) = context.getString(
        when (kind) {
            KIND_HIGH -> R.string.ble_alarm_high_title
            KIND_LOSS -> R.string.ble_alarm_loss_title
            else -> R.string.ble_alarm_low_title
        },
    )

    /** The alarm kinds that own a channel + a melody preference ("low"/"high"/"loss"). */
    val ALARM_KINDS = listOf(KIND_LOW, KIND_HIGH, KIND_LOSS)
    const val KIND_LOW = "low"
    const val KIND_HIGH = "high"
    const val KIND_LOSS = "loss"
}

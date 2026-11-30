package org.universalcgm.sensorlab

import android.content.Context

/**
 * The research flavor's persisted settings — ONE place for every preference key the Libre 2
 * pipeline stores (previously the same keys were declared in three files). Trivial
 * `key = value` storage, trivial to audit: everything lives in the single [FILE].
 *
 * Keys: the stream-active flag (autostart after reboot), the poll interval, the calibration
 * pairs, the alarm thresholds and the per-alarm-kind melodies.
 */
internal object ResearchPrefs {
    const val FILE = "libre2_ble_research"

    const val KEY_STREAM_ACTIVE = "stream_active"
    const val KEY_POLL_MINUTES = "poll_minutes"
    const val KEY_CALIBRATION = "calibration_pairs"

    /** NFC UID of the sensor the calibration pairs belong to (base64). */
    const val KEY_CALIBRATION_SENSOR = "calibration_sensor_uid"
    const val KEY_ALARM_ENABLED = "alarm_enabled"
    const val KEY_ALARM_LOW = "alarm_low"
    const val KEY_ALARM_HIGH = "alarm_high"
    const val KEY_ALARM_SIGNAL_LOSS = "alarm_signal_loss"

    /** The alarm engine version whose channels [NotificationChannels] may need to rebuild. */
    const val KEY_ALARM_ENGINE = "alarm_engine"

    fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Per-alarm-kind melody ("low"/"high"/"loss"): null = default, "none" = vibration only. */
    fun alarmSoundKey(suffix: String) = "alarm_sound_$suffix"

    /** The melody last APPLIED to the channel (channels are immutable once created). */
    fun alarmSoundAppliedKey(suffix: String) = "alarm_sound_${suffix}_applied"

    /** Should the stream run (boot receiver asks after a reboot)? */
    fun isStreamActive(context: Context): Boolean =
        prefs(context).getBoolean(KEY_STREAM_ACTIVE, false)

    fun setStreamActive(context: Context, active: Boolean) {
        prefs(context).edit().putBoolean(KEY_STREAM_ACTIVE, active).apply()
    }
}

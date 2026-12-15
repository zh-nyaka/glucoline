package org.universalcgm.core.database

import android.content.Context

/**
 * The user's insulin choices (owner request 2026-11-26): a bolus and a basal default for
 * the injection dialog, plus the last used profile. Plain SharedPreferences — small,
 * non-sensitive, no DataStore ceremony needed.
 */
class InsulinSelectionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("insulin_selection", Context.MODE_PRIVATE)

    fun bolusId(): String? = prefs.getString(KEY_BOLUS, null)
    fun basalId(): String? = prefs.getString(KEY_BASAL, null)
    fun lastUsedId(): String? = prefs.getString(KEY_LAST, null)

    /** True when insulin/carb curves are drawn ON the glucose chart (owner 2026-11-26). */
    fun mergeCharts(): Boolean = prefs.getBoolean(KEY_MERGE, false)

    /** The pen's / syringe's step, U (owner 2026-12-02: «у шприца шаг 1 ед»). */
    fun doseStep(): Double = prefs.getFloat(KEY_STEP, org.universalcgm.core.model.DoseStep.DEFAULT.toFloat()).toDouble()

    fun setBolusId(id: String?) = prefs.edit().putString(KEY_BOLUS, id).apply()
    fun setBasalId(id: String?) = prefs.edit().putString(KEY_BASAL, id).apply()
    fun setLastUsedId(id: String) = prefs.edit().putString(KEY_LAST, id).apply()
    fun setMergeCharts(merge: Boolean) = prefs.edit().putBoolean(KEY_MERGE, merge).apply()
    fun setDoseStep(units: Double) = prefs.edit().putFloat(KEY_STEP, units.toFloat()).apply()

    private companion object {
        const val KEY_BOLUS = "bolus_profile"
        const val KEY_BASAL = "basal_profile"
        const val KEY_LAST = "last_used_profile"
        const val KEY_MERGE = "merge_charts"
        const val KEY_STEP = "dose_step"
    }
}

/**
 * The last workout, plain prefs. LEGACY since 2026-11-28: the workout HISTORY now lives
 * in Room ([WorkoutRepository]); this store is kept only so [org.universalcgm.sensorlab.AppContainer]
 * can seed the repository from the old prefs once.
 */
class WorkoutStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    fun last(): org.universalcgm.core.model.Workout? {
        val type = prefs.getString("workout_type", null) ?: return null
        val ms = prefs.getLong("workout_at", 0L)
        if (ms == 0L) return null
        val t = org.universalcgm.core.model.WorkoutType.entries.firstOrNull { it.name == type } ?: return null
        val duration = prefs.getInt("workout_duration", 60)
        return org.universalcgm.core.model.Workout(t, java.time.Instant.ofEpochMilli(ms), duration)
    }

    fun set(type: org.universalcgm.core.model.WorkoutType, at: java.time.Instant, durationMinutes: Int = 60) {
        prefs.edit()
            .putString("workout_type", type.name)
            .putLong("workout_at", at.toEpochMilli())
            .putInt("workout_duration", durationMinutes)
            .apply()
    }
}

/** The last menstrual-period start (owner request 2026-11-27): cycle-day factors. */
class CycleStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)

    /** Owner request 2026-11-27 (evening): cycle accounting is opt-in via a checkbox;
     *  off = only the time-of-day segments apply. */
    fun cycleEnabled(): Boolean = prefs.getBoolean("cycle_enabled", true)

    fun setCycleEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("cycle_enabled", enabled).apply()
    }

    fun lastStart(): java.time.LocalDate? =
        prefs.getString("cycle_start", null)?.let(java.time.LocalDate::parse)

    fun setLastStart(date: java.time.LocalDate) {
        prefs.edit().putString("cycle_start", date.toString()).apply()
    }

    /** Current day-of-cycle, or null when the start was never set; wraps at the personal length. */
    fun dayOfCycle(today: java.time.LocalDate = java.time.LocalDate.now()): Int? {
        val start = lastStart() ?: return null
        return org.universalcgm.core.model.MenstrualCycle.dayOfCycle(start, today, cycleLength())
    }

    /** Owner request 2026-12-15: personal cycle length (default 28). */
    fun cycleLength(): Int = prefs.getInt("cycle_length", org.universalcgm.core.model.MenstrualCycle.DEFAULT_LENGTH)

    fun setCycleLength(length: Int) {
        val clamped = length.coerceIn(
            org.universalcgm.core.model.MenstrualCycle.MIN_LENGTH,
            org.universalcgm.core.model.MenstrualCycle.MAX_LENGTH,
        )
        prefs.edit().putInt("cycle_length", clamped).apply()
    }

    /** Owner request 2026-12-15: how many days the period lasts (default 5). */
    fun menstruationDays(): Int = prefs.getInt("menstruation_days", org.universalcgm.core.model.MenstrualCycle.DEFAULT_MENSTRUATION_DAYS)

    fun setMenstruationDays(days: Int) {
        val clamped = days.coerceIn(
            org.universalcgm.core.model.MenstrualCycle.MIN_MENSTRUATION_DAYS,
            org.universalcgm.core.model.MenstrualCycle.MAX_MENSTRUATION_DAYS,
        )
        prefs.edit().putInt("menstruation_days", clamped).apply()
    }
}

package org.universalcgm.core.model

import kotlin.math.roundToInt

/**
 * The meal-timing heuristics the owner uses (2026-11-26, replacing the generic ladder):
 * the first-two-digits rule for the pre-bolus wait, trend-scaled hypo treatment, and
 * no-stacking corrections while insulin hasn't peaked. Educational heuristics, not
 * medical advice — the app is not a medical device.
 *
 * 1. **Pre-bolus (mg/dL)**: wait minutes = the first two digits of the glucose.
 *    132 → wait 13 min; 187 → 18 min. Under 100 and flat → skip the pre-bolus.
 * 2. **Fast fall / low**: scaled to how low AND how fast — not a fixed 15 g;
 *    falling > 2 mg/dL/min at ~85 means ~30 g and recheck in 10 min.
 * 3. **Re-correction**: no stacking inside 3 h of an un-peaked bolus — walk instead.
 *
 * All thresholds and the wait formula work in mg/dL internally; the advice text shows
 * glucose in the display unit passed by the caller.
 */
object GlucoseAdvice {

    data class Advice(
        val kind: Kind,
        /** The line to show (ru, ready to display). */
        val text: String,
    )

    enum class Kind { TREAT_LOW, NO_STACKING, WAIT_TO_EAT, NO_DATA }

    /** Thresholds, mg/dL. */
    const val LOW_MG_DL = 70.0
    const val FLAT_LIMIT_MG_DL = 100.0
    /** Falling faster than this (mg/dL/min) is a "fast fall". */
    const val FAST_FALL_MG_DL_PER_MIN = 2.0
    /** Minutes an un-peaked bolus blocks a re-correction (rule 3). */
    const val NO_STACK_MINUTES = 180L

    /**
     * @param glucoseMgDl the latest CGM estimate in mg/dL
     * @param trendMgDlPerMin the current rate of change (negative = falling)
     * @param minutesSinceGlucose age of the reading; older than 15 min → no advice
     * @param bolusMinutesAgo minutes since the last bolus (null = none)
     * @param bolusPeaked true when the last bolus has already passed its peak
     * @param displayMmolL true when the text should show mmol/L (the app's unit setting)
     */
    fun advise(
        glucoseMgDl: Double?,
        trendMgDlPerMin: Double?,
        minutesSinceGlucose: Long?,
        bolusMinutesAgo: Long?,
        bolusPeaked: Boolean,
        displayMmolL: Boolean = true,
        lastWorkout: Workout? = null,
    ): Advice {
        if (glucoseMgDl == null || minutesSinceGlucose == null || minutesSinceGlucose > 15) {
            return Advice(Kind.NO_DATA, "—")
        }
        val g = glucoseMgDl.roundToInt()
        val falling = trendMgDlPerMin ?: 0.0
        fun fmt(): String =
            if (displayMmolL) mgDlToMmol(glucoseMgDl).toString() else g.toString()

        // System 05 — treat the ARROW, not the habit (TD1 method): the double-arrows-down
        // ladder; flat or slow fall = the classic 15 g / 15 min.
        if (g < LOW_MG_DL || falling <= -FAST_FALL_MG_DL_PER_MIN) {
            val doubleDown = falling <= -3.0
            val grams = if (doubleDown) {
                when {
                    g >= 110 -> 20
                    g >= 95 -> 25
                    g >= 80 -> 30
                    g >= 65 -> 35
                    g >= 50 -> 40
                    else -> 45
                }
            } else {
                when {
                    g < 55 -> 30
                    g < 70 -> 20
                    else -> 15
                }
            }
            val recheck = if (doubleDown) 10 else 15
            val tail = if (doubleDown && g < 50) ". Держи глюкагон под рукой" else ""
            return Advice(
                Kind.TREAT_LOW,
                "Глюкоза ${fmt()} и падает ${"%.1f".format(falling)} мг/дл/мин — " +
                    "съешь $grams г быстрых углеводов, перепроверь через $recheck мин. " +
                    "Лечи один раз, не добавляй «просто потому»$tail",
            )
        }

        // System 05 — predict the workout (TD1): cardio drops now; lifting rises now,
        // drops 12–24 h later.
        if (lastWorkout != null) {
            val hoursAgo = java.time.Duration.between(lastWorkout.at, java.time.Instant.now()).toHours()
            when {
                lastWorkout.type == WorkoutType.CARDIO && hoursAgo < 2 ->
                    return Advice(
                        Kind.WAIT_TO_EAT,
                        "Кардио было ${hoursAgo} ч назад — глюкоза будет падать, режь инсулин и следи за IOB",
                    )
                lastWorkout.type == WorkoutType.LIFTING && hoursAgo < 2 ->
                    return Advice(
                        Kind.WAIT_TO_EAT,
                        "Силовая была ${hoursAgo} ч назад — глюкоза поднимется, потом упадёт через 12–24 ч",
                    )
                lastWorkout.type == WorkoutType.LIFTING && hoursAgo in 12..24 ->
                    return Advice(
                        Kind.TREAT_LOW,
                        "Силовая была ${hoursAgo} ч назад — ждите позднее падение, следи за глюкозой",
                    )
            }
        }

        // System 06 — stop rage bolusing (TD1): time since the last correction decides.
        if (bolusMinutesAgo != null && g > 180) {
            return when {
                bolusMinutesAgo < 90 -> Advice(
                    Kind.NO_STACKING,
                    "Коррекция была ${bolusMinutesAgo} мин назад, пик 60–90 мин — не дублируй, он ещё не сработал. Прогуляйся 15–20 мин",
                )
                bolusMinutesAgo < NO_STACK_MINUTES -> Advice(
                    Kind.NO_STACKING,
                    "Коррекция была ${bolusMinutesAgo} мин назад, инсулин работает 4–5 ч — жди. Прогуляйся 15–20 мин",
                )
                else -> Advice(
                    Kind.WAIT_TO_EAT,
                    "Прошло больше 3 ч, IOB близок к нулю — можно корректировать снова",
                )
            }
        }

        // System 02 — pre-bolus by the first two digits (TD1): arrows shift the wait.
        var waitMin = g / 10
        if (falling <= -1.0) waitMin = (waitMin * 0.6).toInt().coerceAtLeast(5)
        if (falling >= 1.0) waitMin = (waitMin * 1.5).toInt()
        return when {
            g < FLAT_LIMIT_MG_DL && kotlin.math.abs(falling) < 0.5 -> Advice(
                Kind.WAIT_TO_EAT,
                "Глюкоза ${fmt()} и ровная — укол можно вместе с едой",
            )
            bolusMinutesAgo != null && bolusMinutesAgo < 15 -> Advice(
                Kind.WAIT_TO_EAT,
                "Укол сделан — жди ещё ~${(waitMin - bolusMinutesAgo).coerceAtLeast(0)} мин прежде чем есть",
            )
            else -> Advice(
                Kind.WAIT_TO_EAT,
                "Глюкоза ${fmt()} — укол сейчас, ешь через ~$waitMin мин" +
                    (if (falling <= -1.0) " (падает — ждать короче)" else "") +
                    (if (falling >= 1.0) " (растёт — ждать дольше)" else ""),
            )
        }
    }

    /** mg/dL → mmol/L rounded to 0.1 for display. */
    fun mgDlToMmol(mgDl: Double): Double = (mgDl / 18.0182 * 10).roundToInt() / 10.0

    /** mmol/L → mg/dL. */
    fun mmolToMgDl(mmolL: Double): Double = mmolL * 18.0182
}

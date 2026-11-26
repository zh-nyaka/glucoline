package org.universalcgm.core.model

import kotlin.math.roundToInt

/**
 * The classic meal-timing heuristics (owner request 2026-11-26): what to do RIGHT NOW
 * with food and insulin, given the current glucose. These are the standard rules taught
 * in diabetes schools — the "rule of 15" for lows and the pre-bolus wait ladder:
 *
 * - Below 3.9 mmol/L: treat the low FIRST — 15 g fast carbs, wait 15 min, recheck;
 *   food and its bolus wait.
 * - Around target: inject, wait ~15 min, then eat.
 * - Elevated: the higher the glucose, the longer the wait between injection and food
 *   (~30 min at 8–10 mmol/L, ~45 min at 10–13, from ~13: wait for the fall first).
 *
 * Educational heuristics, not medical advice (the app is not a medical device).
 */
object GlucoseAdvice {

    /** One actionable line for the current state. */
    data class Advice(
        val kind: Kind,
        /** The line to show (ru). */
        val text: String,
    )

    enum class Kind { TREAT_LOW, WAIT_TO_EAT, WAIT_FOR_FALL, NO_DATA }

    /** Thresholds in mmol/L (converted to mg/dL internally). */
    const val LOW_MMOL = 3.9
    const val TARGET_MMOL = 7.8
    const val ELEVATED_MMOL = 10.0
    const val HIGH_MMOL = 13.0

    private const val MG_PER_MMOL = 18.0182

    /**
     * @param glucoseMmolL the current CGM estimate (mmol/L), or the latest reading
     * @param minutesSinceGlucose age of that reading; older than 15 min → no advice
     * @param bolusMinutesAgo minutes since the last bolus injection (null = no recent
     *        bolus) — the wait advice only applies right after a meal bolus
     */
    fun advise(
        glucoseMmolL: Double?,
        minutesSinceGlucose: Long?,
        bolusMinutesAgo: Long?,
    ): Advice {
        if (glucoseMmolL == null || minutesSinceGlucose == null || minutesSinceGlucose > 15) {
            return Advice(Kind.NO_DATA, "—")
        }
        return when {
            glucoseMmolL < LOW_MMOL -> Advice(
                Kind.TREAT_LOW,
                "Глюкоза $glucoseMmolL — съешь 15 г быстрых углеводов и подожди 15 мин, потом проверь снова",
            )
            // A fresh meal bolus with glucose in/near target: the classic 15-minute gap.
            bolusMinutesAgo != null && bolusMinutesAgo < 15 && glucoseMmolL < TARGET_MMOL -> Advice(
                Kind.WAIT_TO_EAT,
                "Укол сделан — подожди ~15 мин прежде чем есть",
            )
            glucoseMmolL >= HIGH_MMOL -> Advice(
                Kind.WAIT_FOR_FALL,
                "Глюкоза $glucoseMmolL — сначала дождись снижения, потом делай укол на еду",
            )
            glucoseMmolL >= ELEVATED_MMOL -> Advice(
                Kind.WAIT_TO_EAT,
                "Глюкоза $glucoseMmolL — укол сейчас, ешь через ~45 мин",
            )
            glucoseMmolL >= TARGET_MMOL -> Advice(
                Kind.WAIT_TO_EAT,
                "Глюкоза $glucoseMmolL — укол сейчас, ешь через ~30 мин",
            )
            bolusMinutesAgo != null && bolusMinutesAgo < 15 -> Advice(
                Kind.WAIT_TO_EAT,
                "Укол сделан — подожди ~15 мин прежде чем есть",
            )
            else -> Advice(
                Kind.WAIT_TO_EAT,
                "Глюкоза в норме — можно делать укол и есть через ~15 мин",
            )
        }
    }

    /** mmol/L → mg/dL (helper for callers holding mg/dL). */
    fun mmolToMgDl(mmolL: Double): Double = mmolL * MG_PER_MMOL

    /** mg/dL → mmol/L rounded to 0.1 for display. */
    fun mgDlToMmol(mgDl: Double): Double = (mgDl / MG_PER_MMOL * 10).roundToInt() / 10.0
}

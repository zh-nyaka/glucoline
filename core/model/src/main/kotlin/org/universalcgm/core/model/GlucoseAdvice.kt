package org.universalcgm.core.model

import kotlin.math.roundToInt

/**
 * The meal-timing heuristics the owner uses (TD1 method, 2026-11-26). Educational
 * heuristics, not medical advice — the app is not a medical device.
 *
 * Systems: 02 (pre-bolus by the first two digits, arrows shift the wait), 05 (treat
 * the arrow — the ⇊ carb ladder), 06 (stop rage bolusing), 03/05 workout awareness.
 * All thresholds in mg/dL; text in ru or en.
 */
object GlucoseAdvice {

    data class Advice(
        val kind: Kind,
        val text: String,
    )

    enum class Kind { TREAT_LOW, NO_STACKING, WAIT_TO_EAT, NO_DATA }

    const val LOW_MG_DL = 70.0
    const val FLAT_LIMIT_MG_DL = 100.0
    const val FAST_FALL_MG_DL_PER_MIN = 2.0
    const val NO_STACK_MINUTES = 180L

    fun advise(
        glucoseMgDl: Double?,
        trendMgDlPerMin: Double?,
        minutesSinceGlucose: Long?,
        bolusMinutesAgo: Long?,
        bolusPeaked: Boolean,
        displayMmolL: Boolean = true,
        lastWorkout: Workout? = null,
        english: Boolean = false,
    ): Advice {
        if (glucoseMgDl == null || minutesSinceGlucose == null || minutesSinceGlucose > 15) {
            return Advice(Kind.NO_DATA, "—")
        }
        val g = glucoseMgDl.roundToInt()
        val falling = trendMgDlPerMin ?: 0.0
        fun fmt(): String =
            if (displayMmolL) mgDlToMmol(glucoseMgDl).toString() else g.toString()

        // System 05 — treat the ARROW, not the habit.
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
            val tail = if (doubleDown && g < 50) {
                if (english) ". Keep glucagon on hand" else ". Держи глюкагон под рукой"
            } else ""
            val rate = "%.1f".format(falling)
            return if (english) {
                Advice(
                    Kind.TREAT_LOW,
                    "Glucose ${fmt()} and falling $rate mg/dL/min — eat ${grams}g fast carbs, recheck in $recheck min. Treat once, don't add just because$tail",
                )
            } else {
                Advice(
                    Kind.TREAT_LOW,
                    "Глюкоза ${fmt()} и падает $rate мг/дл/мин — съешь $grams г быстрых углеводов, перепроверь через $recheck мин. Лечи один раз, не добавляй «просто потому»$tail",
                )
            }
        }

        // System 05 — workout awareness.
        if (lastWorkout != null) {
            val hoursAgo = java.time.Duration.between(lastWorkout.at, java.time.Instant.now()).toHours()
            when {
                lastWorkout.type == WorkoutType.CARDIO && hoursAgo < 2 ->
                    return if (english) {
                        Advice(Kind.WAIT_TO_EAT, "Cardio $hoursAgo h ago — glucose will drop, cut insulin and watch IOB")
                    } else {
                        Advice(Kind.WAIT_TO_EAT, "Кардио было $hoursAgo ч назад — глюкоза будет падать, режь инсулин и следи за IOB")
                    }
                lastWorkout.type == WorkoutType.LIFTING && hoursAgo < 2 ->
                    return if (english) {
                        Advice(Kind.WAIT_TO_EAT, "Lifting $hoursAgo h ago — glucose will rise, then drops 12–24 h later")
                    } else {
                        Advice(Kind.WAIT_TO_EAT, "Силовая была $hoursAgo ч назад — глюкоза поднимется, потом упадёт через 12–24 ч")
                    }
                lastWorkout.type == WorkoutType.LIFTING && hoursAgo in 12..24 ->
                    return if (english) {
                        Advice(Kind.TREAT_LOW, "Lifting $hoursAgo h ago — expect the late drop, watch glucose")
                    } else {
                        Advice(Kind.TREAT_LOW, "Силовая была $hoursAgo ч назад — ждите позднее падение, следи за глюкозой")
                    }
            }
        }

        // System 06 — stop rage bolusing.
        if (bolusMinutesAgo != null && g > 180) {
            return when {
                bolusMinutesAgo < 90 -> if (english) {
                    Advice(Kind.NO_STACKING, "Correction $bolusMinutesAgo min ago, peak 60–90 min — don't redose. Walk 15–20 min")
                } else {
                    Advice(Kind.NO_STACKING, "Коррекция была $bolusMinutesAgo мин назад, пик 60–90 мин — не дублируй. Прогуляйся 15–20 мин")
                }
                bolusMinutesAgo < NO_STACK_MINUTES -> if (english) {
                    Advice(Kind.NO_STACKING, "Correction $bolusMinutesAgo min ago, insulin works 4–5 h — wait. Walk 15–20 min")
                } else {
                    Advice(Kind.NO_STACKING, "Коррекция была $bolusMinutesAgo мин назад, инсулин работает 4–5 ч — жди. Прогуляйся 15–20 мин")
                }
                else -> if (english) {
                    Advice(Kind.WAIT_TO_EAT, "Over 3 h since the correction, IOB near zero — you can correct again")
                } else {
                    Advice(Kind.WAIT_TO_EAT, "Прошло больше 3 ч, IOB близок к нулю — можно корректировать снова")
                }
            }
        }

        // System 02 — pre-bolus by the first two digits; arrows shift the wait.
        var waitMin = g / 10
        if (falling <= -1.0) waitMin = (waitMin * 0.6).toInt().coerceAtLeast(5)
        if (falling >= 1.0) waitMin = (waitMin * 1.5).toInt()
        val fallNote = if (falling <= -1.0) {
            if (english) " (falling — shorter wait)" else " (падает — ждать короче)"
        } else ""
        val riseNote = if (falling >= 1.0) {
            if (english) " (rising — longer wait)" else " (растёт — ждать дольше)"
        } else ""
        return when {
            g < FLAT_LIMIT_MG_DL && kotlin.math.abs(falling) < 0.5 -> if (english) {
                Advice(Kind.WAIT_TO_EAT, "Glucose ${fmt()} and flat — bolus with the meal")
            } else {
                Advice(Kind.WAIT_TO_EAT, "Глюкоза ${fmt()} и ровная — укол можно вместе с едой")
            }
            bolusMinutesAgo != null && bolusMinutesAgo < 15 -> {
                val remaining = (waitMin - bolusMinutesAgo).coerceAtLeast(0)
                if (english) {
                    Advice(Kind.WAIT_TO_EAT, "Bolus done — wait ~$remaining more min before eating")
                } else {
                    Advice(Kind.WAIT_TO_EAT, "Укол сделан — жди ещё ~$remaining мин прежде чем есть")
                }
            }
            else -> if (english) {
                Advice(Kind.WAIT_TO_EAT, "Glucose ${fmt()} — bolus now, eat in ~$waitMin min$fallNote$riseNote")
            } else {
                Advice(Kind.WAIT_TO_EAT, "Глюкоза ${fmt()} — укол сейчас, ешь через ~$waitMin мин$fallNote$riseNote")
            }
        }
    }

    fun mgDlToMmol(mgDl: Double): Double = (mgDl / 18.0182 * 10).roundToInt() / 10.0

    fun mmolToMgDl(mmolL: Double): Double = mmolL * 18.0182
}

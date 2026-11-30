package org.universalcgm.core.model

import kotlin.math.roundToInt

/**
 * The meal-timing heuristics the owner uses (TD1 method, 2026-11-26). Educational
 * heuristics, not medical advice — the app is not a medical device.
 *
 * Systems: 02 (pre-bolus by the first two digits, arrows shift the wait), 05 (treat
 * the arrow — the ⇊ carb ladder with household sugar equivalents), 06 (stop rage
 * bolusing), 06b (real IOB vs the correction need — «подожди, а не добавляй»), 03/05
 * workout awareness. All thresholds in mg/dL; text in ru or en.
 */
object GlucoseAdvice {

    data class Advice(
        val kind: Kind,
        /** The full line (screen readers, notifications). */
        val text: String,
        /**
         * Meal advice only (owner 2026-11-30): minutes until eating per carb speed. The
         * screen shows [headline] + one colored dot per speed instead of the long [text].
         */
        val mealWaits: Map<CarbKind, Int>? = null,
        val headline: String? = null,
    )

    enum class Kind { TREAT_LOW, NO_STACKING, WAIT_TO_EAT, KETONES, NO_DATA }

    const val LOW_MG_DL = 70.0
    const val FAST_FALL_MG_DL_PER_MIN = 2.0
    const val NO_STACK_MINUTES = 180L

    /** Carb equivalents for the low-treatment text (owner request 2026-11-28). */
    const val SUGAR_TEASPOON_G = 4.0
    const val SKITTLE_G = 0.9
    const val CARAMEL_G = 5.0

    /**
     * [grams] of fast carbs as household sugar amounts: spoons of sugar, Skittles
     * pieces and plain caramels, all rounded to whole units. Educational heuristics —
     * real candy varies, check the label when it matters.
     */
    fun carbEquivalents(grams: Int, english: Boolean): String {
        val spoons = (grams / SUGAR_TEASPOON_G).roundToInt().coerceAtLeast(1)
        val skittles = (grams / SKITTLE_G).roundToInt().coerceAtLeast(1)
        val caramels = (grams / CARAMEL_G).roundToInt().coerceAtLeast(1)
        return if (english) {
            "(≈$spoons tsp sugar, $skittles Skittles or $caramels ${caramelWord(caramels, english)})"
        } else {
            "(≈$spoons ч. л. сахара, $skittles скитлс или $caramels ${caramelWord(caramels, english)})"
        }
    }

    private fun caramelWord(n: Int, english: Boolean): String {
        if (english) return if (n == 1) "caramel" else "caramels"
        return when {
            n % 10 == 1 && n % 100 != 11 -> "карамелька"
            n % 10 in 2..4 && n % 100 !in 12..14 -> "карамельки"
            else -> "карамелек"
        }
    }

    fun advise(
        glucoseMgDl: Double?,
        trendMgDlPerMin: Double?,
        minutesSinceGlucose: Long?,
        bolusMinutesAgo: Long? = null,
        bolusPeaked: Boolean = false,
        displayMmolL: Boolean = true,
        lastWorkout: Workout? = null,
        english: Boolean = false,
        /** Total bolus insulin on board, units (owner request 2026-11-28). */
        iobUnits: Double? = null,
        /** Insulin sensitivity factor, mg/dL per unit (estimated or the 1800 rule). */
        isfMgDl: Double? = null,
        /** Upper edge of the target range, mg/dL — «норма» for the wait-vs-add check. */
        targetHighMgDl: Double? = null,
        /** Minutes until the last active bolus finishes; null = unknown. */
        insulinEndsInMinutes: Long? = null,
        /** The bolus insulin the user would inject now (Настройки default) — sets the wait. */
        bolusInsulin: InsulinProfile? = null,
        /** The insulin of the last bolus, for the «укол сделан — жди» branch. */
        lastBolusInsulin: InsulinProfile? = null,
    ): Advice {
        if (glucoseMgDl == null || minutesSinceGlucose == null || minutesSinceGlucose > 15) {
            return Advice(Kind.NO_DATA, "—")
        }
        val g = glucoseMgDl.roundToInt()
        val falling = trendMgDlPerMin ?: 0.0
        fun fmt(): String = if (displayMmolL) num(mgDlToMmol(glucoseMgDl), english) else g.toString()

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
            val equivalents = carbEquivalents(grams, english)
            // Owner 2026-11-30: a low is treated with glucose FIRST; the meal and its
            // bolus are planned only after glucose is back in range — no timing here.
            val fallingEn = if (falling <= -0.5) " and falling $rate mg/dL/min" else ""
            val fallingRu = if (falling <= -0.5) " и падает $rate мг/дл/мин" else ""
            return if (english) {
                Advice(
                    Kind.TREAT_LOW,
                    "Glucose ${fmt()}$fallingEn — treat the low: ${grams}g of glucose/fast carbs $equivalents, recheck in $recheck min. Treat once, don't add just because. Plan the meal and bolus only once back in range$tail",
                )
            } else {
                Advice(
                    Kind.TREAT_LOW,
                    "Глюкоза ${fmt()}$fallingRu — купируй гипо: $grams г глюкозы/быстрых углеводов $equivalents, перепроверь через $recheck мин. Лечи один раз, не добавляй «просто потому». Еду и укол планируй, когда вернёшься в диапазон$tail",
                )
            }
        }

        // System 06b — actual IOB against the correction need (owner request
        // 2026-11-28: «если инсулина хватает, чтобы снизить до нормы — в подсказке
        // указать, что надо подождать, а не добавлять»). Bolus IOB × ISF is the
        // expected drop; when it covers the excess above target, the hint says WAIT.
        val targetHigh = targetHighMgDl ?: 180.0
        if (iobUnits != null && isfMgDl != null && isfMgDl > 0 && iobUnits > 0 && g > targetHigh) {
            val expectedDropMgDl = iobUnits * isfMgDl
            val excessMgDl = g - targetHigh
            if (expectedDropMgDl >= excessMgDl) {
                val unitsStr = if (iobUnits == iobUnits.toInt().toDouble()) "${iobUnits.toInt()}" else "%.1f".format(iobUnits)
                // The drop TO THE NORM — the excess above target, the SAME number the
                // calculator's «Коррекция» shows as «чтобы снизить на …» (owner report
                // 2026-11-30: «в советах миллимоли неправильно считает» — this used to print
                // the full IOB drop, a bigger number, under a «до нормы» label).
                val dropRu = if (displayMmolL) {
                    "−${num(mgDlToMmol(excessMgDl), english)} ммоль/л"
                } else {
                    "−${excessMgDl.roundToInt()} мг/дл"
                }
                val dropEn = if (displayMmolL) {
                    "−${num(mgDlToMmol(excessMgDl), english)} mmol/L"
                } else {
                    "−${excessMgDl.roundToInt()} mg/dL"
                }
                val waitNote = insulinEndsInMinutes?.takeIf { it > 0 }?.let { mins ->
                    val h = mins / 60
                    val m = mins % 60
                    when {
                        english && h > 0 -> "another ~$h h $m min"
                        english -> "another ~$m min"
                        h > 0 -> "ещё ~$h ч $m мин"
                        else -> "ещё ~$m мин"
                    }
                }
                return if (english) {
                    Advice(
                        Kind.NO_STACKING,
                        "Glucose ${fmt()} but ~$unitsStr U of insulin is still on board — enough to bring it down to target ($dropEn). Wait${waitNote ?: ""}, don't add more insulin",
                    )
                } else {
                    Advice(
                        Kind.NO_STACKING,
                        "Глюкоза ${fmt()}, но на борту ещё ≈$unitsStr ЕД инсулина — этого хватит, чтобы снизить до нормы ($dropRu). Подожди${waitNote ?: ""}, не добавляй",
                    )
                }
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

        // System 02 — pre-bolus by the first two digits; arrows shift the wait; the carb
        // speed and the insulin's speed shift it further ([MealTiming], owner 2026-11-30).
        val fallNote = if (falling <= -1.0) {
            if (english) " (falling — shorter wait)" else " (падает — ждать короче)"
        } else ""
        val riseNote = if (falling >= 1.0) {
            if (english) " (rising — longer wait)" else " (растёт — ждать дольше)"
        } else ""
        return when {
            bolusMinutesAgo != null && bolusMinutesAgo < 15 -> {
                // The 15-min minimum counts from the injection, so «remaining» may reach 0.
                val waits = MealTiming.waitsByKind(glucoseMgDl, trendMgDlPerMin, lastBolusInsulin ?: bolusInsulin)
                    .mapValues { (_, w) -> (w - bolusMinutesAgo.toInt()).coerceAtLeast(0) }
                mealAdvice(if (english) "Bolus done — eat in:" else "Укол сделан — ешь через:", waits, english)
            }
            else -> mealAdvice(
                if (english) "Glucose ${fmt()} — bolus now, eat in:$fallNote$riseNote" else "Глюкоза ${fmt()} — укол сейчас, ешь через:$fallNote$riseNote",
                MealTiming.waitsByKind(glucoseMgDl, trendMgDlPerMin, bolusInsulin),
                english,
            )
        }
    }

    private fun mealAdvice(headline: String, waits: Map<CarbKind, Int>, english: Boolean): Advice {
        val perKind = waits.entries.joinToString(" · ") { (k, w) -> "${k.displayLabel(english)} ${MealTiming.format(w, english)}" }
        return Advice(Kind.WAIT_TO_EAT, "$headline $perKind", mealWaits = waits, headline = headline)
    }

    fun mgDlToMmol(mgDl: Double): Double = (GlucoseConversion.mgDlToMmol(mgDl) * 10).roundToInt() / 10.0

    fun mmolToMgDl(mmolL: Double): Double = GlucoseConversion.mmolToMgDl(mmolL)

    /**
     * One decimal, locale-consistent with the rest of the UI: a comma in the Russian
     * text, a dot in the English one (the calculator's [org.universalcgm.core.ui.GlucoseFormat]
     * prints the same way — owner report 2026-11-30).
     */
    private fun num(value: Double, english: Boolean): String {
        val s = String.format(java.util.Locale.ROOT, "%.1f", value)
        return if (english) s else s.replace('.', ',')
    }
}

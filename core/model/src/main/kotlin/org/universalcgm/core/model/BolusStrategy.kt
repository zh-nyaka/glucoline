package org.universalcgm.core.model

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * HOW to give a meal dose so glucose stays in range with as few sharp swings as possible
 * (owner request 2026-11-30: «строил стратегию так чтоб оставаться в целевом диапазоне и
 * иметь как можно меньше резких изменений глюкозы»). The TOTAL comes from УК/ФЧИ; the
 * strategy only chooses:
 *
 * - the wait between the injection and the meal, [MealTiming.MIN_WAIT_MIN]..[MealTiming.MAX_WAIT_MIN]
 *   (the owner's rule: never together);
 * - optionally a split into two pen shots — part now, the rest 30–180 min after the meal
 *   (owner's choice 2026-11-30: «время + деление на 2 укола»), kept only when it beats
 *   the best single shot by [SPLIT_GAIN]; or into three (owner 2026-12-02: «можно больше
 *   одного укола, чтоб сахар не выходил за диапазон»), kept only when it beats the best
 *   two-shot plan by [SPLIT_GAIN] again;
 * - a smaller total, in pen steps ([Input.doseStep]), ONLY when every plan with the full
 *   dose is predicted to fall below the range (e.g. a lot of insulin still on board).
 *
 * Each candidate runs through [GlucosePredictor]; the cost (mmol/L terms) weighs time
 * below range [LOW_WEIGHT]× harder than above, adds a little pull to the target inside
 * the range and penalises the step-to-step change squared (sharp rises and drops).
 */
object BolusStrategy {
    const val SPLIT_GAIN = 0.85
    const val HORIZON_MIN = 480
    private const val LOW_WEIGHT = 25.0
    private const val TARGET_WEIGHT = 0.05
    private const val SMOOTH_WEIGHT = 9.0
    private val SPLIT_FRACTIONS = listOf(0.75, 0.6, 0.5)
    private val SECOND_AFTER_MEAL = listOf(30, 60, 90, 120, 150, 180)
    /** Three shots: the shares, the second after the meal, the third after the second. */
    private val TRIPLE_FRACTIONS = listOf(Triple(0.5, 0.3, 0.2), Triple(0.4, 0.35, 0.25), Triple(0.6, 0.25, 0.15))
    private val TRIPLE_SECOND_AFTER_MEAL = listOf(30, 60, 90, 120)
    private val TRIPLE_THIRD_AFTER_SECOND = listOf(60, 120, 180)
    private const val MIN_SHOT_U = 1.0
    /** 3.9 mmol/L: below it the meal is a hypo treatment, not a dosing case. */
    const val HYPO_MG_DL = 70.0

    data class Input(
        val startMgDl: Double,
        val trendMgDlPerMin: Double?,
        /** Boluses already injected (negative offsets) — their remaining action. */
        val onBoard: List<InsulinEvent>,
        /** Recent meals still absorbing (negative offsets). */
        val recentCarbs: List<CarbEvent>,
        /** Effective carbs of the planned meal, g (the curve says how fast). */
        val mealGrams: Double,
        val mealCurve: CarbCurve,
        /** The total from УК/ФЧИ, U (in [doseStep]s). */
        val totalUnits: Double,
        val insulin: InsulinProfile,
        val coefficients: GlucoseCoefficients,
        val lowMgDl: Double,
        val highMgDl: Double,
        val targetMgDl: Double,
        /** The basal's own drift (owner 2026-12-01) and the wall-clock "now" it is read at. */
        val drift: BasalDriftRate = BasalDriftRate.NONE,
        val now: java.time.Instant = java.time.Instant.EPOCH,
        /**
         * The waits the search may pick from. The caller anchors them at [MealTiming]'s rule
         * (owner report 2026-12-01: at 5.4 mmol/L on Fiasp the dashboard said 15 min, the
         * calculator 45 — «smoothest» on paper, but a long wait at normal glucose walks into
         * the meal falling).
         */
        val minWaitMinutes: Int = MealTiming.MIN_WAIT_MIN,
        val maxWaitMinutes: Int = MealTiming.MAX_WAIT_MIN,
        /** The pen's step, U ([DoseStep]). */
        val doseStep: Double = DoseStep.DEFAULT,
    ) {
        /**
         * The lowest the plan may dip. Starting under a raised range bottom (but not in a
         * hypo) the floor is the hypo line itself: the start point always failed «≥ low» and
         * the meal dose was cut to 0 (audit 2026-12-02).
         */
        val floorMgDl: Double
            get() = if (startMgDl < lowMgDl && startMgDl >= HYPO_MG_DL) HYPO_MG_DL else lowMgDl
    }

    /** One pen shot, [offsetMinutes] from now. */
    data class Shot(val offsetMinutes: Int, val units: Double)

    data class Score(
        val cost: Double,
        val minMgDl: Double,
        val maxMgDl: Double,
        /** Share of predicted points inside the target range, %. */
        val inRangePercent: Int,
        /** Steepest predicted 15-min rise / drop, mg/dL (both ≥ 0). */
        val maxRise15MgDl: Double,
        val maxDrop15MgDl: Double,
    )

    data class Plan(val shots: List<Shot>, val mealOffsetMinutes: Int, val curve: List<GlucosePoint>, val score: Score) {
        val totalUnits: Double get() = shots.sumOf { it.units }
    }

    data class Result(
        val plan: Plan,
        /** The best single-shot plan, for comparison (== [plan] when no split won). */
        val singleShot: Plan,
        /** Set when the total was lowered to keep the prediction out of a low. */
        val reducedFromUnits: Double? = null,
    )

    fun plan(input: Input): Result {
        var total = input.totalUnits
        var best = search(input, total)
        while (best.plan.score.minMgDl < input.floorMgDl && total > 0.0) {
            total = (total - input.doseStep).coerceAtLeast(0.0)
            best = search(input, total)
        }
        return if (total < input.totalUnits) best.copy(reducedFromUnits = input.totalUnits) else best
    }

    /**
     * The best plan for [total]. Staying out of a low is a hard rule, not a cost: among
     * the candidates that never drop below the range the cheapest wins; only when none
     * does is the cheapest overall returned (and [plan] then lowers the total).
     */
    private fun search(input: Input, total: Double): Result {
        val waits = (input.minWaitMinutes..maxOf(input.minWaitMinutes, input.maxWaitMinutes) step 5).toList()
        val single = pick(waits.map { w -> simulate(input, w, listOf(Shot(0, total))) }, input)!!
        val minShot = maxOf(MIN_SHOT_U, input.doseStep)
        if (total < 2 * minShot) return Result(single, single)
        val splits = waits.flatMap { w ->
            SPLIT_FRACTIONS.flatMap { f ->
                val first = DoseStep.round(total * f, input.doseStep)
                val second = DoseStep.round(total - first, input.doseStep)
                if (first < minShot || second < minShot) {
                    emptyList()
                } else {
                    SECOND_AFTER_MEAL.map { after -> simulate(input, w, listOf(Shot(0, first), Shot(w + after, second))) }
                }
            }
        }
        val split = pick(splits, input)
        val two = if (split != null && split.beats(single, input)) split else single
        if (total < 3 * minShot) return Result(two, single)
        val triples = waits.flatMap { w ->
            TRIPLE_FRACTIONS.flatMap { (a, b, _) ->
                val first = DoseStep.round(total * a, input.doseStep)
                val second = DoseStep.round(total * b, input.doseStep)
                val third = DoseStep.round(total - first - second, input.doseStep)
                if (first < minShot || second < minShot || third < minShot) {
                    emptyList()
                } else {
                    TRIPLE_SECOND_AFTER_MEAL.flatMap { s2 ->
                        TRIPLE_THIRD_AFTER_SECOND.map { s3 ->
                            simulate(input, w, listOf(Shot(0, first), Shot(w + s2, second), Shot(w + s2 + s3, third)))
                        }
                    }
                }
            }
        }
        val triple = pick(triples, input)
        return Result(if (triple != null && triple.beats(two, input)) triple else two, single)
    }

    /** More shots only for a clear gain: safer, or as safe and [SPLIT_GAIN] cheaper. */
    private fun Plan.beats(other: Plan, input: Input) =
        (safe(input) && !other.safe(input)) ||
            (safe(input) == other.safe(input) && score.cost < other.score.cost * SPLIT_GAIN)

    private fun pick(plans: List<Plan>, input: Input): Plan? =
        plans.filter { it.safe(input) }.minByOrNull { it.score.cost } ?: plans.minByOrNull { it.score.cost }

    private fun Plan.safe(input: Input) = score.minMgDl >= input.floorMgDl

    private fun simulate(input: Input, waitMinutes: Int, shots: List<Shot>): Plan {
        val insulin = input.onBoard + shots.filter { it.units > 0 }.map { InsulinEvent(it.offsetMinutes.toDouble(), it.units, input.insulin) }
        val carbs = input.recentCarbs + CarbEvent(waitMinutes.toDouble(), input.mealGrams, input.mealCurve)
        val curve = GlucosePredictor.predict(
            input.startMgDl, input.trendMgDlPerMin, insulin, carbs, input.coefficients, HORIZON_MIN,
            input.drift, input.now,
        )
        return Plan(shots, waitMinutes, curve, score(curve, input))
    }

    fun score(curve: List<GlucosePoint>, input: Input): Score {
        val low = mmol(input.lowMgDl)
        val high = mmol(input.highMgDl)
        val target = mmol(input.targetMgDl)
        var cost = 0.0
        var inRange = 0
        for (i in 1 until curve.size) {
            val g = mmol(curve[i].mgDl)
            cost += when {
                g < low -> LOW_WEIGHT * (low - g) * (low - g)
                g > high -> (g - high) * (g - high)
                else -> TARGET_WEIGHT * (g - target) * (g - target)
            }
            val d = g - mmol(curve[i - 1].mgDl)
            cost += SMOOTH_WEIGHT * d * d
            if (curve[i].mgDl in input.lowMgDl..input.highMgDl) inRange++
        }
        val per15 = 15 / GlucosePredictor.STEP_MIN
        val changes = (per15 until curve.size).map { curve[it].mgDl - curve[it - per15].mgDl }
        return Score(
            cost = cost,
            minMgDl = curve.minOf { it.mgDl },
            maxMgDl = curve.maxOf { it.mgDl },
            inRangePercent = if (curve.size > 1) (inRange * 100.0 / (curve.size - 1)).roundToInt() else 100,
            maxRise15MgDl = changes.maxOrNull()?.coerceAtLeast(0.0) ?: 0.0,
            maxDrop15MgDl = changes.minOrNull()?.let { abs(minOf(it, 0.0)) } ?: 0.0,
        )
    }

    private fun mmol(mgDl: Double) = GlucoseConversion.mgDlToMmol(mgDl)

}

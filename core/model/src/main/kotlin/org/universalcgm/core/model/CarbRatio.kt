package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * Insulin-sensitivity factor (фактор чувствительности к инсулину, мг/дл на единицу)
 * estimation from the user's own records (owner request 2026-11-26). The classic
 * correction-test method: a bolus given WITHOUT food nearby is a correction; the BG
 * drop over its action window divided by the dose is the sensitivity:
 * `ISF = (BG_before − BG_after) / units`. The **median** over usable events is the
 * estimate (robust, Autotune-style); the 1800 rule (`1800/TDD`) is the reference.
 */
object InsulinSensitivityEstimator {

    /** One usable correction-dose event with its per-event sensitivity. */
    data class Event(
        val dose: InsulinDose,
        val glucoseStartMgDl: Double,
        val glucoseEndMgDl: Double,
        /** The insulin's drop over the action window, mg/dL: start − end, + the basal drift. */
        val dropMgDl: Double,
        /** This event's ISF, mg/dL per unit (null when unusable). */
        val isfMgDl: Double?,
    )

    data class Result(
        val events: List<Event>,
        /**
         * The ISF fit for dosing, mg/dL/U: the median of the usable events once there are
         * [MIN_EVENTS], kept within [MIN_OF_1800]..[MAX_OF_1800] × the 1800 rule; null
         * before that (owner's data 2026-12-01: ONE correction gave 8.2 mmol/L per unit
         * against the rule's 2.4, and a calculator on it would under-dose badly).
         */
        val medianIsfMgDl: Double?,
        /** Mean total daily insulin over recorded days, units. */
        val tdd: Double,
        /** The 1800-rule reference, mg/dL/U (null when tdd == 0). */
        val reference1800: Double?,
        /** The plain median of the usable events, however few — for display only. */
        val rawMedianIsfMgDl: Double? = medianIsfMgDl,
        val usableCount: Int = 0,
    )

    const val MIN_EVENTS = 3
    const val MIN_OF_1800 = 0.5
    const val MAX_OF_1800 = 2.0

    private val CHECK_END = Duration.ofHours(4)
    private val GLUCOSE_TOLERANCE = Duration.ofMinutes(15)
    private val GLUCOSE_END_TOLERANCE = Duration.ofMinutes(30)
    private val MEAL_BEFORE = Duration.ofHours(2)
    private val OTHER_BOLUS_WINDOW = Duration.ofHours(4)

    fun estimate(
        doses: List<InsulinDose>,
        meals: List<CarbMeal>,
        glucose: List<Measurement>,
        now: Instant,
        bolusKinds: Set<InsulinKind> = setOf(InsulinKind.RAPID, InsulinKind.SHORT),
        /** The basal's own drift over the window is not the bolus's doing (owner 2026-12-01). */
        drift: BasalDriftRate = BasalDriftRate.NONE,
    ): Result {
        val sortedGlucose = glucose
            .filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }
            .sortedBy { it.measuredAt }
        val boluses = doses.mapNotNull { d ->
            val p = InsulinCatalog.byId(d.profileId) ?: return@mapNotNull null
            if (p.kind in bolusKinds) d else null
        }.sortedBy { it.injectedAt }
        val events = boluses.mapIndexedNotNull { index, dose ->
            // A correction = no meal anywhere near the action window.
            val mealConflict = meals.any { m ->
                m.eatenAt >= dose.injectedAt.minus(MEAL_BEFORE) && m.eatenAt <= dose.injectedAt.plus(CHECK_END)
            }
            if (mealConflict) return@mapIndexedNotNull null
            // No overlapping other bolus (its action would mix into the drop).
            val bolusConflict = boluses.withIndex().any { (i, other) ->
                i != index &&
                    other.injectedAt >= dose.injectedAt.minus(OTHER_BOLUS_WINDOW) &&
                    other.injectedAt <= dose.injectedAt.plus(OTHER_BOLUS_WINDOW)
            }
            if (bolusConflict) return@mapIndexedNotNull null
            val start = nearestGlucose(sortedGlucose, dose.injectedAt, GLUCOSE_TOLERANCE) ?: return@mapIndexedNotNull null
            val endAt = dose.injectedAt + CHECK_END
            if (endAt > now) return@mapIndexedNotNull null
            val end = nearestGlucose(sortedGlucose, endAt, GLUCOSE_END_TOLERANCE) ?: return@mapIndexedNotNull null
            // A too-weak basal would have lifted glucose meanwhile: the insulin did more.
            val drop = start.valueMgDl - end.valueMgDl + drift.accumulated(dose.injectedAt, endAt)
            // A tiny drop says "nothing happened" (basal covered it); a huge one is an
            // outlier (missed carbs earlier, exercise…). Small doses are too noisy.
            val usable = drop in 20.0..150.0 && dose.units >= 0.5
            Event(dose, start.valueMgDl, end.valueMgDl, drop, if (usable) drop / dose.units else null)
        }
        val values = events.mapNotNull { it.isfMgDl }.sorted()
        val tdd = CarbRatioEstimator.tdd(doses, now)
        val reference = if (tdd > 0) 1800.0 / tdd else null
        val raw = values.getOrNull(values.size / 2)
        val trusted = raw?.takeIf { values.size >= MIN_EVENTS }
            ?.let { m -> reference?.let { m.coerceIn(it * MIN_OF_1800, it * MAX_OF_1800) } ?: m }
        return Result(
            events = events,
            medianIsfMgDl = trusted,
            tdd = tdd,
            reference1800 = reference,
            rawMedianIsfMgDl = raw,
            usableCount = values.size,
        )
    }

    private fun nearestGlucose(sorted: List<Measurement>, at: Instant, tolerance: Duration): Measurement? {
        var best: Measurement? = null
        var bestDelta = Long.MAX_VALUE
        for (m in sorted) {
            val d = abs(Duration.between(at, m.measuredAt).toMillis())
            if (d < bestDelta) {
                bestDelta = d
                best = m
            }
        }
        return best?.takeIf { bestDelta <= tolerance.toMillis() }
    }
}

/**
 * Carb-ratio (углеводный коэффициент, г/ЕД) estimation from the user's own records
 * (owner request 2026-11-26). Method follows the community standards:
 *
 * - **Meal analysis** (the manual method from "Think Like a Pancreas" and the pump
 *   bolus-wizard literature, and the idea OpenAPS Autotune automates —
 *   https://openaps.readthedocs.io/en/latest/docs/Customize-Iterate/autotune.html):
 *   for every meal with a matching bolus and glucose before/after,
 *   `CR = carbs / (units + ΔBG / ISF)` — ΔBG (mg/dL) between the pre-meal glucose and
 *   the glucose ~4 h later; a positive Δ means the bolus was short by Δ/ISF units.
 *   The **median** of per-event CRs is the estimate (Autotune's robust choice).
 * - **500 rule** for a starting reference: `CR ≈ 500 / TDD` (rapid insulin; 450 for
 *   short human insulin), with TDD = total daily insulin (bolus + basal).
 * - **1800 rule** for the default ISF: `ISF ≈ 1800 / TDD` mg/dL per unit.
 *
 * Estimates are for review, not automatic dosing: per-event rows are exposed so outliers
 * are visible before anything is adopted.
 */
object CarbRatioEstimator {

    /** One usable meal+bolus+glucose event with its per-event ratio. */
    data class Event(
        val meal: CarbMeal,
        val bolus: InsulinDose,
        /** Pre-meal glucose, mg/dL. */
        val glucoseStartMgDl: Double,
        /** Glucose ~4 h later, mg/dL. */
        val glucoseEndMgDl: Double,
        /** The meal's ΔBG, mg/dL: end − start, − the basal drift. */
        val deltaMgDl: Double,
        /** This event's carb ratio, g/U (null when the correction leaves no usable bolus). */
        val carbRatio: Double?,
    )

    data class Result(
        val events: List<Event>,
        /** Median of the usable per-event ratios, g/U; null when nothing is usable. */
        val medianCarbRatio: Double?,
        /** Mean total daily insulin over recorded days, units (0 when no insulin recorded). */
        val tdd: Double,
        /** The 500-rule reference, g/U (null when tdd == 0). */
        val reference500: Double?,
        /** The 1800-rule default ISF, mg/dL/U (null when tdd == 0). */
        val defaultIsfMgDl: Double?,
    )

    /** Glucose check window: the meal's absorption end ± tolerance. */
    private val CHECK_END = Duration.ofHours(4)
    private val GLUCOSE_TOLERANCE = Duration.ofMinutes(15)
    private val BOLUS_BEFORE_MEAL = Duration.ofMinutes(30)
    private val BOLUS_AFTER_MEAL = Duration.ofMinutes(15)

    /**
     * @param glucose CGM measurements (any order)
     * @param isfMgDl insulin sensitivity factor in mg/dL per unit (from settings or the
     *        1800-rule default)
     * @param bolusKinds which insulin kinds count as meal boluses
     */
    fun estimate(
        meals: List<CarbMeal>,
        doses: List<InsulinDose>,
        glucose: List<Measurement>,
        isfMgDl: Double,
        now: Instant,
        bolusKinds: Set<InsulinKind> = setOf(InsulinKind.RAPID, InsulinKind.SHORT),
        /** The basal's own drift over the 4 h is not the meal's doing (owner 2026-12-01). */
        drift: BasalDriftRate = BasalDriftRate.NONE,
    ): Result {
        val sortedGlucose = glucose
            .filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }
            .sortedBy { it.measuredAt }
        val boluses = doses.mapNotNull { d ->
            val p = InsulinCatalog.byId(d.profileId) ?: return@mapNotNull null
            if (p.kind in bolusKinds) d else null
        }
        val events = meals.sortedBy { it.eatenAt }.mapNotNull { meal ->
            val bolus = boluses
                .filter { Duration.between(it.injectedAt, meal.eatenAt) <= BOLUS_AFTER_MEAL && Duration.between(meal.eatenAt, it.injectedAt) <= BOLUS_BEFORE_MEAL }
                .minByOrNull { abs(Duration.between(it.injectedAt, meal.eatenAt).toMillis()) }
                ?: return@mapNotNull null
            val start = nearestGlucose(sortedGlucose, meal.eatenAt, GLUCOSE_TOLERANCE) ?: return@mapNotNull null
            val end = nearestGlucose(sortedGlucose, meal.eatenAt + CHECK_END, GLUCOSE_TOLERANCE) ?: return@mapNotNull null
            if (end.measuredAt > now) return@mapNotNull null // not finished yet
            val delta = end.valueMgDl - start.valueMgDl - drift.accumulated(meal.eatenAt, meal.eatenAt + CHECK_END)
            if (abs(delta) > 100.0) return@mapNotNull null // outlier: missed carbs or something else
            val corrected = bolus.units + delta / isfMgDl
            val ratio = if (corrected > 0.2) meal.carbsGrams / corrected else null
            Event(meal, bolus, start.valueMgDl, end.valueMgDl, delta, ratio)
        }
        val ratios = events.mapNotNull { it.carbRatio }.sorted()
        val median = ratios.getOrNull(ratios.size / 2)
        val tdd = tdd(doses, now)
        return Result(
            events = events,
            medianCarbRatio = median,
            tdd = tdd,
            reference500 = if (tdd > 0) 500.0 / tdd else null,
            defaultIsfMgDl = if (tdd > 0) 1800.0 / tdd else null,
        )
    }

    /** Mean insulin per recorded day (bolus + basal) over the last 30 days. */
    fun tdd(doses: List<InsulinDose>, now: Instant): Double {
        if (doses.isEmpty()) return 0.0
        val windowStart = now.minus(Duration.ofDays(30))
        val dosesIn = doses.filter { it.injectedAt >= windowStart && it.injectedAt <= now }
        if (dosesIn.isEmpty()) return 0.0
        val earliest = dosesIn.minOf { it.injectedAt }
        val days = maxOf(Duration.between(earliest, now).toDays().coerceAtLeast(1), 1)
        return dosesIn.sumOf { it.units } / days
    }

    private fun nearestGlucose(sorted: List<Measurement>, at: Instant, tolerance: Duration): Measurement? {
        var best: Measurement? = null
        var bestDelta = Long.MAX_VALUE
        for (m in sorted) {
            val d = abs(Duration.between(at, m.measuredAt).toMillis())
            if (d < bestDelta) {
                bestDelta = d
                best = m
            }
        }
        return best?.takeIf { bestDelta <= tolerance.toMillis() }
    }
}

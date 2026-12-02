package org.universalcgm.core.model

import java.time.Instant
import kotlin.math.ceil
import kotlin.math.max

/**
 * «Стоит ли добавить болюс» (owner request 2026-12-01) — decided on the PREDICTION, not
 * on «IOB × ISF vs the excess» alone. [GlucosePredictor] runs from the current glucose
 * and trend with everything that is still acting: the boluses on board, the meals still
 * absorbing and the basal's own drift ([BasalDriftRate]). Then:
 *
 * - the curve dips below the range → [Decision.LowAhead]: no insulin; how many fast
 *   carbs would keep the dip at the target;
 * - it settles at or under the top of the range → [Decision.Enough]: wait, don't add;
 * - it settles above → the correction from the settled value to the target, band by band
 *   ([GlucoseCoefficients.correctionUnits]), rounded DOWN to 0.5 U and lowered further
 *   until the curve with it never dips below the range → [Decision.Add]; nothing left →
 *   [Decision.WaitHigh].
 *
 * Educational estimate, not dosing advice.
 */
object CorrectionAdvisor {
    const val MIN_HORIZON_MIN = 180
    const val MAX_HORIZON_MIN = 360

    data class Input(
        val startMgDl: Double,
        val trendMgDlPerMin: Double?,
        val onBoard: List<InsulinEvent>,
        val recentCarbs: List<CarbEvent>,
        val coefficients: GlucoseCoefficients,
        /** The insulin a correction would be given with. */
        val insulin: InsulinProfile,
        val lowMgDl: Double,
        /** Settling above this calls for a correction: the range top (advice) or the target (calculator). */
        val highMgDl: Double,
        val targetMgDl: Double,
        val drift: BasalDriftRate = BasalDriftRate.NONE,
        val now: Instant = Instant.EPOCH,
        /** The pen's step, U ([DoseStep]). */
        val doseStep: Double = DoseStep.DEFAULT,
    )

    sealed interface Decision {
        /** Where glucose settles with no change, mg/dL. */
        val settledMgDl: Double

        data class LowAhead(override val settledMgDl: Double, val minMgDl: Double, val inMinutes: Int, val carbsGrams: Int) : Decision
        data class Enough(override val settledMgDl: Double) : Decision
        data class Add(override val settledMgDl: Double, val units: Double, val settledWithMgDl: Double) : Decision
        /** Settles high, but any extra insulin would dip below the range on the way. */
        data class WaitHigh(override val settledMgDl: Double, val minMgDl: Double) : Decision
    }

    fun decide(input: Input): Decision {
        val horizon = horizon(input)
        val base = predict(input, horizon, extraUnits = 0.0)
        val settled = base.last().mgDl
        val dip = base.drop(1).minByOrNull { it.mgDl }!!
        if (dip.mgDl < input.lowMgDl) {
            val csf = input.coefficients.isfAt(dip.mgDl) / input.coefficients.crAt(dip.mgDl)
            val grams = ceil((input.targetMgDl - dip.mgDl) / csf).toInt().coerceAtLeast(1)
            return Decision.LowAhead(settled, dip.mgDl, dip.minute, grams)
        }
        if (settled <= input.highMgDl) return Decision.Enough(settled)

        val step = input.doseStep
        var units = DoseStep.floor(input.coefficients.correctionUnits(settled, input.targetMgDl), step)
        // Less than one pen step to the target: nothing to add.
        if (units < step) return Decision.Enough(settled)
        // The new shot must work out fully within the check, its dip included.
        val withHorizon = max(horizon, input.insulin.delayMinutes + input.insulin.durationMinutes)
        while (units >= step) {
            val with = predict(input, withHorizon, units)
            if (with.drop(1).minOf { it.mgDl } >= input.lowMgDl) return Decision.Add(settled, units, with.last().mgDl)
            units -= step
        }
        return Decision.WaitHigh(settled, base.minOf { it.mgDl })
    }

    /** Until the last bolus and meal have worked out (and a new shot mostly has), 3–6 h. */
    private fun horizon(input: Input): Int {
        val insulinEnd = input.onBoard.maxOfOrNull { it.offsetMinutes + it.profile.delayMinutes + it.profile.durationMinutes } ?: 0.0
        val carbsEnd = input.recentCarbs.maxOfOrNull { e ->
            // The first minute the meal is fully absorbed, from now; 5-min search.
            var m = max(0.0, -e.offsetMinutes)
            while (e.curve.absorbedFraction(m) < 0.999 && m < MAX_HORIZON_MIN * 2) m += 5
            m + e.offsetMinutes
        } ?: 0.0
        return max(insulinEnd, carbsEnd).toInt().coerceIn(MIN_HORIZON_MIN, MAX_HORIZON_MIN)
    }

    private fun predict(input: Input, horizon: Int, extraUnits: Double): List<GlucosePoint> =
        GlucosePredictor.predict(
            input.startMgDl,
            input.trendMgDlPerMin,
            input.onBoard + if (extraUnits > 0) listOf(InsulinEvent(0.0, extraUnits, input.insulin)) else emptyList(),
            input.recentCarbs,
            input.coefficients,
            horizon,
            input.drift,
            input.now,
        )
}

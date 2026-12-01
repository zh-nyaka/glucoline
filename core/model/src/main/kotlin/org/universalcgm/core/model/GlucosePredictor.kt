package org.universalcgm.core.model

import java.time.Instant
import kotlin.math.max

/** Cumulative absorption of a meal: the fraction absorbed [minutes] after eating (0..1). */
fun interface CarbCurve {
    fun absorbedFraction(minutes: Double): Double

    companion object {
        /** The generic speed-class curve ([CarbKind] peak/duration on the dm61 shape). */
        fun of(kind: CarbKind): CarbCurve = CarbCurve { m -> if (m <= 0) 0.0 else 1.0 - CarbAction.remaining(kind, m) }
    }
}

/** A personal curve sampled every [stepMinutes] from minute 0; 1 after the last sample. */
class SampledCarbCurve(val stepMinutes: Int, val fractions: List<Double>) : CarbCurve {
    override fun absorbedFraction(minutes: Double): Double {
        if (minutes <= 0 || fractions.isEmpty()) return 0.0
        val pos = minutes / stepMinutes
        val i = pos.toInt()
        if (i >= fractions.size - 1) return 1.0
        val f = pos - i
        return (fractions[i] * (1 - f) + fractions[i + 1] * f).coerceIn(0.0, 1.0)
    }
}

/** An injection, [offsetMinutes] from now (negative = already injected). */
data class InsulinEvent(val offsetMinutes: Double, val units: Double, val profile: InsulinProfile)

/** A meal, [offsetMinutes] from now; [grams] are effective carbs on [curve]. */
data class CarbEvent(val offsetMinutes: Double, val grams: Double, val curve: CarbCurve)

/** One predicted point: minutes from now → glucose, mg/dL. */
data class GlucosePoint(val minute: Int, val mgDl: Double)

/**
 * Forward glucose simulation for the calculator's strategy (owner request 2026-11-30:
 * «учитывал начальный уровень глюкозы и строил стратегию»). Every [STEP_MIN] minutes:
 *
 * - insulin absorbed in the step (dm61 IOB difference) × ISF at the CURRENT glucose;
 * - carbs absorbed in the step × ISF/CR at the current glucose (the carb sensitivity);
 * - the CGM trend as momentum, fading linearly to zero over [MOMENTUM_MIN].
 *
 * Coefficients follow the glucose band as the curve moves ([GlucoseCoefficients]), so
 * a correction from 16 mmol/L slows down as it reaches the more sensitive bands. The
 * basal's own error is added as [BasalDriftRate] (owner 2026-12-01; [BasalDriftRate.NONE]
 * = it holds glucose flat). A model for comparing strategies, not a forecast.
 */
object GlucosePredictor {
    const val STEP_MIN = 5
    const val MOMENTUM_MIN = 30
    const val DEFAULT_HORIZON_MIN = 360
    private const val FLOOR_MG_DL = 39.0

    fun predict(
        startMgDl: Double,
        trendMgDlPerMin: Double?,
        insulin: List<InsulinEvent>,
        carbs: List<CarbEvent>,
        coefficients: GlucoseCoefficients,
        horizonMinutes: Int = DEFAULT_HORIZON_MIN,
        drift: BasalDriftRate = BasalDriftRate.NONE,
        /** Wall-clock time of minute 0 — the drift depends on the time of day. */
        startAt: Instant = Instant.EPOCH,
    ): List<GlucosePoint> {
        val points = ArrayList<GlucosePoint>(horizonMinutes / STEP_MIN + 1)
        var g = startMgDl
        points += GlucosePoint(0, g)
        val trend = trendMgDlPerMin ?: 0.0
        var t = 0
        while (t < horizonMinutes) {
            val t1 = t + STEP_MIN
            val insulinUnits = insulin.sumOf { e ->
                val a = t - e.offsetMinutes
                val b = t1 - e.offsetMinutes
                if (b <= 0) 0.0 else e.units * (InsulinAction.iobRemaining(e.profile, max(a, 0.0)) - InsulinAction.iobRemaining(e.profile, b))
            }
            val carbGrams = carbs.sumOf { e ->
                e.grams * (e.curve.absorbedFraction(t1 - e.offsetMinutes) - e.curve.absorbedFraction(t - e.offsetMinutes))
            }
            val isf = coefficients.isfAt(g)
            val csf = isf / coefficients.crAt(g)
            val momentum = trend * STEP_MIN * max(0.0, 1.0 - (t + STEP_MIN / 2.0) / MOMENTUM_MIN)
            val basal = drift.accumulated(startAt.plusSeconds(t * 60L), startAt.plusSeconds(t1 * 60L))
            g = max(FLOOR_MG_DL, g - insulinUnits * isf + carbGrams * csf + momentum + basal)
            t = t1
            points += GlucosePoint(t, g)
        }
        return points
    }
}

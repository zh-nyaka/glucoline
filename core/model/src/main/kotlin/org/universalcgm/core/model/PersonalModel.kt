package org.universalcgm.core.model

import java.time.Instant
import java.time.ZoneId

/**
 * Everything learned from the records, in the order that keeps the effects apart (owner
 * request 2026-12-01: «выделить влияние инсулинов отдельно друг от друга… и разной еды»):
 *
 * 1. the basal's own drift from the quiet stretches ([BasalDrift]) — it needs no ISF;
 * 2. ISF from the corrections, the drift taken out ([InsulinSensitivityEstimator]);
 * 3. the carb ratio from the meals through that ISF, the drift taken out ([CarbRatioEstimator]);
 * 4. the glucose-band factors from the same events ([GlucoseBands]);
 * 5. how good the forecast built on all that is, and its learned corrections ([ForecastLearning]).
 *
 * The CGM is first moved onto the meter values ([MeterRecalibration]): the meter is the truth.
 *
 * One place, so the calculator, «Моя еда», Здоровье and the dashboard advice all bend
 * the same way. [coefficients] then lays the owner's typed values over the estimates.
 */
class PersonalModel private constructor(
    val basal: BasalDrift.Result,
    val drift: BasalDriftRate,
    val sensitivity: InsulinSensitivityEstimator.Result,
    /** Correction-test median ISF, else the 1800 rule; mg/dL/U. */
    val isfMgDl: Double?,
    val carbRatioEstimate: CarbRatioEstimator.Result?,
    val isfBands: List<GlucoseBands.BandFactor>,
    val crBands: List<GlucoseBands.BandFactor>,
    /** The forecast's backtest and corrections; null without coefficients. */
    val forecast: ForecastLearning.Result? = null,
) {
    /** The corrections the forecasts apply (identity when nothing is learned). */
    val forecastFactors: ForecastLearning.Factors get() = forecast?.factors ?: ForecastLearning.Factors()

    /** Meal-analysis median carb ratio, g/U. */
    val carbRatio: Double? get() = carbRatioEstimate?.medianCarbRatio

    /**
     * УК/ФЧИ as functions of glucose: typed values win, else the estimates; band factors
     * typed, else from the data, else 1. Null without both an ISF and a carb ratio.
     */
    fun coefficients(
        typedIsfMgDl: Double? = null,
        typedCarbRatio: Double? = null,
        typedBandFactors: List<Double?> = emptyList(),
    ): GlucoseCoefficients? {
        val isf = typedIsfMgDl ?: isfMgDl ?: return null
        val cr = typedCarbRatio ?: carbRatio ?: return null
        return GlucoseCoefficients(
            carbRatio = cr,
            isfMgDl = isf,
            crFactors = GlucoseBands.BANDS.indices.map { typedBandFactors.getOrNull(it) ?: crBands.getOrNull(it)?.factor ?: 1.0 },
            isfFactors = GlucoseBands.BANDS.indices.map { typedBandFactors.getOrNull(it) ?: isfBands.getOrNull(it)?.factor ?: 1.0 },
        )
    }

    companion object {
        fun learn(
            cgm: List<Measurement>,
            meals: List<CarbMeal>,
            doses: List<InsulinDose>,
            workouts: List<Workout>,
            zone: ZoneId,
            now: Instant,
            /**
             * The owner's typed УК/ФЧИ/band factors. The forecast learns its corrections on the
             * coefficients the advice really uses — a correction found against the estimates
             * and laid over the typed values bent them up to 60 % (audit 2026-12-02).
             */
            typedIsfMgDl: Double? = null,
            typedCarbRatio: Double? = null,
            typedBandFactors: List<Double?> = emptyList(),
        ): PersonalModel {
            // The meter is the truth: every analysis sees the CGM moved onto it.
            val recal = MeterRecalibration.apply(cgm)
            val basal = BasalDrift.analyze(recal, meals, doses, workouts, zone, now)
            // Owner request 2026-12-10 («феномен рассвета — пусть учтёт его при дозе»):
            // the dawn OWNS 03:00–08:00 — its rise is measured directly on the fasted
            // nights, the basal drift covers the rest of the day; never both at once.
            // One model → the dashboard forecast, the calculator and the correction
            // advice all see the same morning rise and stay consistent.
            val dawn = DawnPhenomenon.detect(recal, meals, doses, zone, now)
            val drift = dawn.dawnRate(zone)?.let { rate ->
                val base = basal.rate()
                BasalDriftRate { at ->
                    if (at.atZone(zone).hour in 3..7) rate.mgDlPerHourAt(at) else base.mgDlPerHourAt(at)
                }
            } ?: basal.rate()
            val sensitivity = InsulinSensitivityEstimator.estimate(doses, meals, recal, now, drift = drift)
            val isf = sensitivity.medianIsfMgDl ?: CoefficientEstimates.isf1800(doses, now)
            val cr = isf?.let { CarbRatioEstimator.estimate(meals, doses, recal, it, now, drift = drift) }
            val model = PersonalModel(
                basal = basal,
                drift = drift,
                sensitivity = sensitivity,
                isfMgDl = isf,
                carbRatioEstimate = cr,
                isfBands = GlucoseBands.factors(sensitivity.events, { it.glucoseStartMgDl }, { it.isfMgDl }),
                crBands = cr?.events.orEmpty().let { ev -> GlucoseBands.factors(ev, { it.glucoseStartMgDl }, { it.carbRatio }) },
            )
            val coefficients = model.coefficients(typedIsfMgDl, typedCarbRatio, typedBandFactors) ?: return model
            return PersonalModel(
                model.basal, model.drift, model.sensitivity, model.isfMgDl, model.carbRatioEstimate, model.isfBands, model.crBands,
                // Recalibrates by itself — handed the raw rows so it isn't applied twice.
                forecast = ForecastLearning.learn(cgm, meals, doses, coefficients, drift, now),
            )
        }
    }
}

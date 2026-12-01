package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * «Сколько данных и хватает ли их анализу» for the diagnostic report (owner request
 * 2026-12-01, after a report that held only BLE events). Counts only — no glucose values,
 * no slopes, no coefficients — so the report keeps its «no glucose values» promise.
 *
 * What each analysis needs, and where the numbers come from:
 * - CGM coverage and gaps: a gap over [BasalDrift]'s 20 min breaks a quiet stretch;
 * - quiet days per time-of-day block vs [BasalDrift.MIN_DAYS] ([PersonalModel.basal]);
 * - usable correction tests (ISF) and meal events (carb ratio) of [PersonalModel].
 */
object DataSufficiency {
    const val LOOK_BACK_DAYS = 14L
    const val GAP_MIN = 20L
    /** A CGM day counts when it has at least this many hours of readings. */
    const val FULL_DAY_HOURS = 12
    private const val SLOT_MIN = 5L

    data class Block(val label: String, val quietDays: Int, val verdict: BasalDrift.Verdict)

    data class Report(
        val lookBackDays: Long,
        val cgmReadings: Int,
        /** Local days with ≥ [FULL_DAY_HOURS] h of CGM. */
        val cgmFullDays: Int,
        /** Share of 5-min slots with a reading, from the first reading in the window to now, %. */
        val cgmCoveragePercent: Int,
        val cgmGapsOver20Min: Int,
        val cgmLongestGapMinutes: Long,
        val bolusDoses: Int,
        val basalDays: Int,
        val meals: Int,
        val mealsWithBolus: Int,
        val workouts: Int,
        val blocks: List<Block>,
        val usableCorrections: Int,
        val usableMealRatios: Int,
        /** Quiet stretches ignored for the basal because nothing was recorded around them. */
        val unloggedQuietStretches: Int = 0,
        /** Meter values that moved the CGM history ([MeterRecalibration]). */
        val meterAnchors: Int = 0,
        /** The forecast's backtest — accuracy is an error size, not a glucose value. */
        val forecast: ForecastLearning.Result? = null,
    )

    fun summarize(
        cgm: List<Measurement>,
        meals: List<CarbMeal>,
        doses: List<InsulinDose>,
        workouts: List<Workout>,
        zone: ZoneId,
        now: Instant,
    ): Report {
        val from = now.minus(Duration.ofDays(LOOK_BACK_DAYS))
        val points = cgm.filter {
            it.sourceType == MeasurementSource.CGM && it.usableForAnalysis &&
                it.measuredAt >= from && it.measuredAt <= now
        }.sortedBy { it.measuredAt }
        val slots = points.map { it.measuredAt.epochSecond / (SLOT_MIN * 60) }.toSet()
        val totalSlots = points.firstOrNull()?.let { Duration.between(it.measuredAt, now).toMinutes() / SLOT_MIN + 1 } ?: 0
        val gaps = points.zipWithNext { a, b -> Duration.between(a.measuredAt, b.measuredAt).toMinutes() } +
            listOfNotNull(points.lastOrNull()?.let { Duration.between(it.measuredAt, now).toMinutes() })
        val fullDays = slots.groupBy { Instant.ofEpochSecond(it * SLOT_MIN * 60).atZone(zone).toLocalDate() }
            .count { (_, s) -> s.size * SLOT_MIN >= FULL_DAY_HOURS * 60 }

        val inWindow = { t: Instant -> t >= from && t <= now }
        val boluses = doses.filter { inWindow(it.injectedAt) && InsulinCatalog.byId(it.profileId)?.kind?.bolus == true }
        val basalDays = doses.filter { inWindow(it.injectedAt) && InsulinCatalog.byId(it.profileId)?.kind?.bolus == false }
            .map { it.injectedAt.atZone(zone).toLocalDate() }.distinct().size
        val recentMeals = meals.filter { inWindow(it.eatenAt) }
        val mealsWithBolus = recentMeals.count { m ->
            boluses.any { Duration.between(it.injectedAt, m.eatenAt).abs() <= Duration.ofMinutes(30) }
        }

        val model = PersonalModel.learn(cgm, meals, doses, workouts, zone, now)
        return Report(
            lookBackDays = LOOK_BACK_DAYS,
            cgmReadings = points.size,
            cgmFullDays = fullDays,
            cgmCoveragePercent = if (totalSlots > 0) (100 * slots.size / totalSlots).toInt().coerceAtMost(100) else 0,
            cgmGapsOver20Min = gaps.count { it > GAP_MIN },
            cgmLongestGapMinutes = gaps.maxOrNull() ?: 0,
            bolusDoses = boluses.size,
            basalDays = basalDays,
            meals = recentMeals.size,
            mealsWithBolus = mealsWithBolus,
            workouts = workouts.count { inWindow(it.at) },
            blocks = model.basal.blocks.map { Block(it.segment.label, it.days, it.verdict) },
            usableCorrections = model.sensitivity.events.count { it.isfMgDl != null },
            usableMealRatios = model.carbRatioEstimate?.events.orEmpty().count { it.carbRatio != null },
            unloggedQuietStretches = model.basal.unloggedPieces,
            meterAnchors = MeterRecalibration.anchors(cgm).size,
            forecast = model.forecast,
        )
    }

    /** «key: value» lines for the report header; machine-readable, one fact per line. */
    fun lines(r: Report): List<String> = buildList {
        add("data_window_days: ${r.lookBackDays}")
        add("data_cgm_readings: ${r.cgmReadings}")
        add("data_cgm_full_days_${FULL_DAY_HOURS}h: ${r.cgmFullDays}")
        add("data_cgm_coverage_pct: ${r.cgmCoveragePercent}")
        add("data_cgm_gaps_over_${GAP_MIN}min: ${r.cgmGapsOver20Min}")
        add("data_cgm_longest_gap_min: ${r.cgmLongestGapMinutes}")
        add("data_bolus_doses: ${r.bolusDoses}")
        add("data_basal_days: ${r.basalDays}")
        add("data_meals: ${r.meals}")
        add("data_meals_with_bolus: ${r.mealsWithBolus}")
        add("data_workouts: ${r.workouts}")
        add("data_basal_quiet_unlogged: ${r.unloggedQuietStretches}")
        r.blocks.forEach { add("data_basal_quiet_days[${it.label}]: ${it.quietDays}/${BasalDrift.MIN_DAYS} ${it.verdict}") }
        add("data_isf_corrections_usable: ${r.usableCorrections}")
        add("data_carb_ratio_meals_usable: ${r.usableMealRatios}")
        add("data_meter_anchors: ${r.meterAnchors}")
        r.forecast?.let { f ->
            f.before.zip(f.after).forEach { (b, a) ->
                add("data_forecast_${b.horizonMin}min: windows=${b.windows} mae_mgdl=${b.maeMgDl.toInt()} after_mae_mgdl=${a.maeMgDl.toInt()}")
            }
            add("data_forecast_factors: insulin=${"%.2f".format(java.util.Locale.ROOT, f.factors.insulin)} " +
                CarbKind.entries.joinToString(" ") { "${it.id}=${"%.2f".format(java.util.Locale.ROOT, f.factors.carb(it))}" })
            add("data_forecast_timing: " + (f.factors.insulinSpeed.entries.sortedBy { it.key }.map { "${it.key}=${"%.2f".format(java.util.Locale.ROOT, it.value)}" } +
                f.factors.carbSpeed.entries.sortedBy { it.key }.map { "${it.key.id}=${"%.2f".format(java.util.Locale.ROOT, it.value)}" }).joinToString(" ").ifEmpty { "reference" })
            add("data_forecast_observed: insulin=${"%.2f".format(java.util.Locale.ROOT, f.observed.insulin)} " +
                CarbKind.entries.joinToString(" ") { "${it.id}=${"%.2f".format(java.util.Locale.ROOT, f.observed.carb(it))}" })
        }
    }
}

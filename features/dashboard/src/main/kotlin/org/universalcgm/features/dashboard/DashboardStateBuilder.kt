package org.universalcgm.features.dashboard

import org.universalcgm.core.charts.ChartModelBuilder
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.drivers.demo.DemoGlucoseGenerator
import java.time.Duration
import java.time.Instant
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.GlucoseTrend

/**
 * Builds the [DashboardUiState] from [DashboardInputs] — a pure function of the collected
 * data (repository + settings + entries + clock), rebuilt on every tick. Kept out of the
 * ViewModel so the rendering rules (window/tail/TIR/advice) are readable and testable on
 * their own.
 */
internal fun buildDashboardState(
    raw: DashboardInputs,
    demo: DemoGlucoseGenerator,
    englishAdvice: Boolean,
    isfMgDl: Double?,
    adviceModel: AdviceModel? = null,
): DashboardUiState {
    // «Любое значение глюкометра — истина» (owner 2026-12-01): the chart, TIR and the advice
    // see the CGM moved onto the meter values; the stored rows stay as the sensor said them.
    val i = raw.copy(persisted = org.universalcgm.core.model.MeterRecalibration.apply(raw.persisted))
    val liveEnd = i.windowEnd ?: i.now
    val cgm = i.persisted
        .filter { it.sourceType == MeasurementSource.CGM && it.measuredAt <= i.now }
        .sortedBy { it.measuredAt }
    // The forecast from the newest fresh CGM value (owner 2026-12-01).
    val forecast = cgm.lastOrNull()
        ?.takeIf { Duration.between(it.measuredAt, i.now).toMinutes() <= 15 }
        ?.let { latest -> forecastCurve(i, adviceModel, latest.valueMgDl, GlucoseTrend.rateOf(cgm, fallbackToOldest = true)) }
        .orEmpty()
    // Owner request 2026-11-26: the chart must NOT end at "now" — live, it runs on to the
    // front edge (the end of the last bolus / meal action or of the forecast), so the tail
    // is visible on the plot itself. Panned, it shows exactly the window.
    val front = frontEdge(i, forecast)
    val tailEnd = if (i.windowEnd == null) front else liveEnd
    val chartEnd = maxOf(liveEnd, tailEnd)
    val demoData = if (i.demoMode) demo.series(i.now.minus(TimeWindow.D7.duration), i.now) else emptyList()
    val visibleSources = if (i.demoMode) i.selected else i.selected - MeasurementSource.DEMO
    val chart = ChartModelBuilder.build(
        i.persisted + demoData, i.window, i.now, i.unit, visibleSources,
        end = chartEnd,
        // The left edge stays anchored to the LIVE window — the tail extension must never
        // slide the view into the future (owner 2026-11-26).
        start = liveEnd.minus(i.window.duration),
        topMgDl = i.chartTopMgDl,
    )
    // One synchronized time axis (owner request 2026-11-26): the action curves share the
    // glucose chart's domain; the tails clip at the window edge, and the full peak/end
    // times live in the legend lines.
    val insulinCurves = org.universalcgm.core.charts.ActivityOverlayBuilder.buildInsulin(
        doses = i.entries.doses,
        chartStart = chart.start,
        chartEnd = chartEnd,
        now = i.now,
        english = englishAdvice,
    )
    val carbCurves = org.universalcgm.core.charts.ActivityOverlayBuilder.buildCarbs(
        meals = i.entries.meals,
        chartStart = chart.start,
        chartEnd = chartEnd,
        now = i.now,
        english = englishAdvice,
    )
    val overlay = org.universalcgm.core.charts.ActivityOverlayBuilder.combine(
        insulinCurves, carbCurves, chartEnd, i.now,
    )
    // Owner request 2026-11-28: workouts whose span intersects the visible window become
    // tinted bands on the chart (характер — цвет, длительность — ширина).
    val visibleWorkouts = i.entries.workouts.filter { w ->
        val end = w.at.plusSeconds(w.durationMinutes * 60L)
        end > chart.start && w.at < chart.end
    }
    return DashboardUiState(
        now = i.now,
        unit = i.unit,
        window = i.window,
        selectedSources = i.selected,
        demoMode = i.demoMode,
        targetLowMgDl = i.targetLow,
        targetHighMgDl = i.targetHigh,
        chartHeightDp = i.chartHeightDp,
        workouts = visibleWorkouts,
        latestManual = i.persisted.filter { it.sourceType == MeasurementSource.MANUAL_METER && it.measuredAt <= i.now }
            .maxByOrNull { it.measuredAt },
        latestCgm = cgm.lastOrNull(),
        cgmTrend = cgmTrend(cgm, i.now),
        timeInRange = org.universalcgm.core.charts.TimeInRange.compute(
            i.persisted.filter {
                it.sourceType == MeasurementSource.CGM &&
                    it.usableForAnalysis &&
                    // TIR stays on the LIVE window — the future tail (chart extension for
                    // insulin/food) has no samples and must not slide the band.
                    it.measuredAt >= liveEnd.minus(i.window.duration) && it.measuredAt <= liveEnd
            }.map { it.valueMgDl },
            i.targetLow,
            i.targetHigh,
        ),
        advice = buildGlucoseAdvice(i, cgm, englishAdvice, isfMgDl, adviceModel, forecast),
        mealWaitsNow = mealWaitsNow(i, cgm, adviceModel),
        recentBolus = i.entries.doses
            .filter { org.universalcgm.core.model.InsulinCatalog.byId(it.profileId)?.kind?.bolus == true && it.injectedAt <= i.now }
            .maxByOrNull { it.injectedAt }
            ?.takeIf { Duration.between(it.injectedAt, i.now).toMinutes() <= org.universalcgm.core.model.GlucoseAdvice.MEAL_BOLUS_WINDOW_MIN },
        forecast = forecast.map { i.now.plusSeconds(it.minute * 60L) to it.mgDl },
        frontEdge = front,
        hbA1c = org.universalcgm.core.charts.HbA1cEstimate.compute(
            i.persisted.filter {
                it.sourceType == MeasurementSource.CGM &&
                    it.usableForAnalysis &&
                    it.measuredAt >= liveEnd.minus(i.window.duration) && it.measuredAt <= liveEnd
            }.map { it.valueMgDl },
        ),
        sensorWear = i.sensorWear,
        chartPanned = i.windowEnd != null,
        overlay = overlay,
        curvesOnGlucoseChart = i.merged,
        overlayLegend = overlay?.curves ?: emptyList(),
        chart = chart,
    )
}

/**
 * «Укол сейчас — есть через…» per carb speed, for the injection dialog (owner request
 * 2026-12-02: «при вводе инсулина пишется когда есть»).
 */
private fun mealWaitsNow(i: DashboardInputs, cgm: List<Measurement>, model: AdviceModel?): Map<org.universalcgm.core.model.CarbKind, Int>? {
    // Without a fresh CGM value: the rule's default wait (no glucose / trend shift).
    val latest = cgm.lastOrNull()?.takeIf { Duration.between(it.measuredAt, i.now).toMinutes() <= 15 }
    val timing = model?.factors ?: org.universalcgm.core.model.ForecastLearning.Factors()
    val insulin = i.bolusInsulinId?.let(org.universalcgm.core.model.InsulinCatalog::byId)?.let { timing.profile(it) }
    // Owner request 2026-12-15: «пусть смотрит как инсулин и углеводы действуют на
    // реальном человеке и подбирает чтоб компенсировали без пиков» — simulate the curve
    // when the personal model is ready; fall back to the formula without data.
    val personal = model?.coefficients?.let { coeffs ->
        val target = i.targetLow + (i.targetHigh - i.targetLow) / 2.0
        org.universalcgm.core.model.PersonalMealTiming.optimalWaits(
            coefficients = coeffs,
            insulin = insulin,
            carbPeaks = CarbKind.entries.associateWith { timing.carbPeakMinutes(it) },
            glucoseMgDl = latest?.valueMgDl,
            targetMgDl = target,
            trendMgDlPerMin = latest?.let { GlucoseTrend.rateOf(cgm, fallbackToOldest = true) },
        )
    }
    return personal ?: org.universalcgm.core.model.MealTiming.waitsByKind(
        latest?.valueMgDl, latest?.let { GlucoseTrend.rateOf(cgm, fallbackToOldest = true) }, insulin, timing::carbPeakMinutes,
    )
}

/** Libre-style arrow from the last CGM measurements: ≥3 min apart, within 15 min. */
private fun cgmTrend(sorted: List<Measurement>, now: Instant): org.universalcgm.core.model.TrendDirection? =
    GlucoseTrend.rateOf(sorted, fallbackToOldest = true)?.let(org.universalcgm.core.model.TrendDirection::fromRateMgDlPerMin)

/**
 * What the prediction-based «добавлять или нет» needs from the records (owner request
 * 2026-12-01): УК/ФЧИ with band factors (typed, else learned) and the basal's drift.
 */
internal class AdviceModel(
    val coefficients: org.universalcgm.core.model.GlucoseCoefficients?,
    val drift: org.universalcgm.core.model.BasalDriftRate,
    /** The calculator's aim — corrections are counted to it. */
    val targetMgDl: Double,
    /** Recently eaten measured dishes — their meals run on the dish's own curve. */
    val dishes: List<org.universalcgm.core.model.FoodResponseAnalyzer.Response> = emptyList(),
    /** The forecast's learned corrections (owner 2026-12-01). */
    val factors: org.universalcgm.core.model.ForecastLearning.Factors = org.universalcgm.core.model.ForecastLearning.Factors(),
)

private const val RECENT_INSULIN_H = 8L

/**
 * How far ahead the chart may go (owner request 2026-12-01: «передний край — граница
 * действия последнего инсулина или прогноза»): the end of the last BOLUS or meal action,
 * or of the forecast, whichever is later; never before now, at most 12 h ahead. Basal is
 * left out — its 20–42 h would flatten every short window.
 */
internal fun frontEdge(i: DashboardInputs, forecast: List<org.universalcgm.core.model.GlucosePoint>): Instant {
    val insulinEnds = i.entries.doses.mapNotNull { d ->
        val p = org.universalcgm.core.model.InsulinCatalog.byId(d.profileId)?.takeIf { it.kind.bolus } ?: return@mapNotNull null
        d.injectedAt.plusSeconds((p.delayMinutes + p.durationMinutes) * 60L)
    }
    val carbEnds = i.entries.meals.map { it.eatenAt.plusSeconds(it.kind.durationMinutes * 60L) }
    val forecastEnd = forecast.lastOrNull()?.let { i.now.plusSeconds(it.minute * 60L) }
    val edge = (insulinEnds + carbEnds + listOfNotNull(forecastEnd)).filter { it > i.now }.maxOrNull() ?: i.now
    return minOf(edge, i.now.plusSeconds(FRONT_CAP_H * 3600))
}

private const val FRONT_CAP_H = 12L

/** What every forecast starts from: the boluses still acting and the meals absorbing (or just planned). */
private class ForecastStart(
    val onBoard: List<org.universalcgm.core.model.InsulinEvent>,
    val carbs: List<org.universalcgm.core.model.CarbEvent>,
    /** УК/ФЧИ with the learned corrections applied. */
    val coefficients: org.universalcgm.core.model.GlucoseCoefficients,
)

private fun forecastStart(i: DashboardInputs, model: AdviceModel?, g: Double): ForecastStart? {
    val coefficients = model?.coefficients ?: return null
    val onBoard = i.entries.doses.mapNotNull { d ->
        val profile = org.universalcgm.core.model.InsulinCatalog.byId(d.profileId)?.takeIf { it.kind.bolus } ?: return@mapNotNull null
        val minutes = Duration.between(d.injectedAt, i.now).toMinutes()
        if (minutes < 0 || minutes > RECENT_INSULIN_H * 60) null
        else org.universalcgm.core.model.InsulinEvent(-minutes.toDouble(), d.units, profile)
    }
    val carbs = org.universalcgm.core.model.RecentCarbs.events(
        i.entries.meals, i.now, model.dishes, coefficients, g, model.factors::carb, model.factors::carbCurve,
    )
    // Each insulin on the owner's own time scale (owner request 2026-12-01).
    return ForecastStart(model.factors.events(onBoard), carbs, model.factors.applyTo(coefficients))
}

/** Forecast horizon for the chart line and the «через 1 / 2 ч» text. */
private const val FORECAST_MIN = 180

/**
 * Where glucose is heading with what was injected and eaten (owner request 2026-12-01:
 * «прогноз над графиком … должен учитывать введённый инсулин и употреблённые углеводы»).
 */
private fun forecastCurve(i: DashboardInputs, model: AdviceModel?, g: Double?, trend: Double?): List<org.universalcgm.core.model.GlucosePoint> {
    val start = g?.let { forecastStart(i, model, it) } ?: return emptyList()
    return org.universalcgm.core.model.GlucosePredictor.predict(
        g, trend, start.onBoard, start.carbs, start.coefficients, FORECAST_MIN, model!!.drift, i.now,
    )
}

/** Boluses still acting and meals still absorbing → [org.universalcgm.core.model.CorrectionAdvisor]. */
private fun correctionDecision(
    i: DashboardInputs,
    model: AdviceModel?,
    glucoseMgDl: Double?,
    trend: Double?,
    lastBolusInsulin: org.universalcgm.core.model.InsulinProfile?,
): org.universalcgm.core.model.CorrectionAdvisor.Decision? {
    val g = glucoseMgDl ?: return null
    val start = forecastStart(i, model, g) ?: return null
    val insulin = model!!.factors.profile(
        i.bolusInsulinId?.let(org.universalcgm.core.model.InsulinCatalog::byId)
            ?: lastBolusInsulin ?: org.universalcgm.core.model.InsulinCatalog.byId("aspart")!!,
    )
    return org.universalcgm.core.model.CorrectionAdvisor.decide(
        org.universalcgm.core.model.CorrectionAdvisor.Input(
            startMgDl = g,
            trendMgDlPerMin = trend,
            onBoard = start.onBoard,
            recentCarbs = start.carbs,
            coefficients = start.coefficients,
            insulin = insulin,
            lowMgDl = i.targetLow,
            highMgDl = i.targetHigh,
            targetMgDl = model!!.targetMgDl,
            drift = model.drift,
            now = i.now,
            doseStep = i.doseStep,
        ),
    )
}

private fun buildGlucoseAdvice(
    i: DashboardInputs,
    cgmSorted: List<Measurement>,
    englishAdvice: Boolean,
    isfMgDl: Double?,
    adviceModel: AdviceModel?,
    forecast: List<org.universalcgm.core.model.GlucosePoint>,
): org.universalcgm.core.model.GlucoseAdvice.Advice {
    val timing = adviceModel?.factors ?: org.universalcgm.core.model.ForecastLearning.Factors()
    val latestCgm = cgmSorted.lastOrNull()
    val ageMin = latestCgm?.let { Duration.between(it.measuredAt, i.now).toMinutes() }
    // Trend: the rate between the newest CGM point and one 3-15 min back.
    val trend = GlucoseTrend.rateOf(cgmSorted, fallbackToOldest = true)
    val bolusDoses = i.entries.doses.filter { d ->
        org.universalcgm.core.model.InsulinCatalog.byId(d.profileId)?.kind?.bolus == true
    }
    val lastBolus = bolusDoses.maxByOrNull { it.injectedAt }
    val bolusAgo = lastBolus?.let { Duration.between(it.injectedAt, i.now).toMinutes() }
    val bolusPeaked = lastBolus?.let { bolus ->
        org.universalcgm.core.model.InsulinCatalog.byId(bolus.profileId)?.let { profile ->
            bolusAgo!! >= (profile.delayMinutes + profile.peakMinutes)
        }
    } ?: true
    // Owner request 2026-11-28: the real bolus IOB (units) and an ISF estimate feed the
    // "enough insulin to reach target → wait, don't add" branch of the advice.
    val iobUnits = bolusDoses.sumOf { d ->
        val profile = org.universalcgm.core.model.InsulinCatalog.byId(d.profileId) ?: return@sumOf 0.0
        val minutes = Duration.between(d.injectedAt, i.now).toMinutes().toDouble()
        org.universalcgm.core.model.InsulinAction.unitsOnBoard(profile, minutes, d.units)
    }
    val insulinEndsInMinutes = bolusDoses.mapNotNull { d ->
        val profile = org.universalcgm.core.model.InsulinCatalog.byId(d.profileId) ?: return@mapNotNull null
        val remaining = (profile.delayMinutes + profile.durationMinutes) -
            Duration.between(d.injectedAt, i.now).toMinutes()
        if (remaining > 0) remaining else null
    }.maxOrNull()
    return org.universalcgm.core.model.GlucoseAdvice.advise(
        glucoseMgDl = latestCgm?.valueMgDl,
        trendMgDlPerMin = trend,
        minutesSinceGlucose = ageMin,
        bolusMinutesAgo = bolusAgo,
        bolusPeaked = bolusPeaked,
        displayMmolL = i.unit == GlucoseUnit.MMOL_L,
        lastWorkout = i.entries.workouts.maxByOrNull { it.at },
        english = englishAdvice,
        iobUnits = iobUnits,
        isfMgDl = isfMgDl,
        targetHighMgDl = i.targetHigh,
        insulinEndsInMinutes = insulinEndsInMinutes,
        // The «ешь через» wait on the owner's own insulin and carb timing (owner 2026-12-01).
        bolusInsulin = i.bolusInsulinId?.let(org.universalcgm.core.model.InsulinCatalog::byId)?.let { timing.profile(it) },
        lastBolusInsulin = lastBolus?.let { org.universalcgm.core.model.InsulinCatalog.byId(it.profileId) }?.let { timing.profile(it) },
        carbPeakMinutes = timing::carbPeakMinutes,
        sensorCheck = org.universalcgm.core.model.SensorAgreement.latest(i.persisted, i.now),
        mealMinutesAgo = i.entries.meals.filter { it.eatenAt <= i.now }.maxByOrNull { it.eatenAt }
            ?.let { Duration.between(it.eatenAt, i.now).toMinutes() },
        forecastMgDl = forecast.filter { it.minute == 60 || it.minute == 120 }.associate { it.minute to it.mgDl },
        bolusAwaitsMeal = lastBolus != null && bolusAgo != null &&
            bolusAgo <= org.universalcgm.core.model.GlucoseAdvice.MEAL_BOLUS_WINDOW_MIN &&
            lastBolus.units >= org.universalcgm.core.model.GlucoseAdvice.MEAL_BOLUS_MIN_UNITS &&
            i.entries.meals.none { it.eatenAt >= lastBolus.injectedAt.minus(Duration.ofMinutes(30)) },
        correction = correctionDecision(
            i, adviceModel,
            latestCgm?.takeIf { (ageMin ?: Long.MAX_VALUE) <= 15 }?.valueMgDl,
            trend,
            lastBolus?.let { org.universalcgm.core.model.InsulinCatalog.byId(it.profileId) },
        ),
    )
}

package org.universalcgm.features.dashboard

import org.universalcgm.core.charts.ChartModelBuilder
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.drivers.demo.DemoGlucoseGenerator
import java.time.Duration
import java.time.Instant
import org.universalcgm.core.model.GlucoseTrend

/**
 * Builds the [DashboardUiState] from [DashboardInputs] — a pure function of the collected
 * data (repository + settings + entries + clock), rebuilt on every tick. Kept out of the
 * ViewModel so the rendering rules (window/tail/TIR/advice) are readable and testable on
 * their own.
 */
internal fun buildDashboardState(
    i: DashboardInputs,
    demo: DemoGlucoseGenerator,
    englishAdvice: Boolean,
    isfMgDl: Double?,
): DashboardUiState {
    val liveEnd = i.windowEnd ?: i.now
    // Owner request 2026-11-26: the chart must NOT end at "now" — it extends to the end of
    // still-active FOOD and BOLUS insulin action, so the tail is visible on the plot
    // itself. Basal is deliberately excluded: its 20–42 h span would flatten short
    // windows; the tail is capped at 12 h.
    val tailEnd = if (i.windowEnd == null) {
        val insulinEnds = i.entries.doses.mapNotNull { d ->
            val p = org.universalcgm.core.model.InsulinCatalog.byId(d.profileId) ?: return@mapNotNull null
            d.injectedAt.plusSeconds(((p.delayMinutes + p.durationMinutes) * 60L))
        }
        val carbEnds = i.entries.meals.map { it.eatenAt.plusSeconds(it.kind.durationMinutes * 60L) }
        val rawTail = (insulinEnds + carbEnds).filter { it > i.now }.maxOrNull() ?: i.now
        val cap = i.now.plusSeconds(12 * 3600)
        if (rawTail > cap) cap else rawTail
    } else {
        liveEnd
    }
    val chartEnd = maxOf(liveEnd, tailEnd)
    val demoData = if (i.demoMode) demo.series(i.now.minus(TimeWindow.D7.duration), i.now) else emptyList()
    val visibleSources = if (i.demoMode) i.selected else i.selected - MeasurementSource.DEMO
    val chart = ChartModelBuilder.build(
        i.persisted + demoData, i.window, i.now, i.unit, visibleSources,
        end = chartEnd,
        // The left edge stays anchored to the LIVE window — the tail extension must never
        // slide the view into the future (owner 2026-11-26).
        start = liveEnd.minus(i.window.duration),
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
    val cgm = i.persisted
        .filter { it.sourceType == MeasurementSource.CGM && it.measuredAt <= i.now }
        .sortedBy { it.measuredAt }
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
                    it.qualityStatus != org.universalcgm.core.model.QualityStatus.INVALID &&
                    // TIR stays on the LIVE window — the future tail (chart extension for
                    // insulin/food) has no samples and must not slide the band.
                    it.measuredAt >= liveEnd.minus(i.window.duration) && it.measuredAt <= liveEnd
            }.map { it.valueMgDl },
            i.targetLow,
            i.targetHigh,
        ),
        advice = buildGlucoseAdvice(i, cgm, englishAdvice, isfMgDl),
        ketoneAdvice = buildKetoneAdvice(i, englishAdvice),
        hbA1c = org.universalcgm.core.charts.HbA1cEstimate.compute(
            i.persisted.filter {
                it.sourceType == MeasurementSource.CGM &&
                    it.qualityStatus != org.universalcgm.core.model.QualityStatus.INVALID &&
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

/** Libre-style arrow from the last CGM measurements: ≥3 min apart, within 15 min. */
private fun cgmTrend(sorted: List<Measurement>, now: Instant): org.universalcgm.core.model.TrendDirection? =
    GlucoseTrend.rateOf(sorted, fallbackToOldest = true)?.let(org.universalcgm.core.model.TrendDirection::fromRateMgDlPerMin)

/**
 * ISF for the IOB-based advice (owner request 2026-11-28): the correction-test median when
 * the data has one, else the 1800-rule over the recorded TDD. Bounded to the last 30 days
 * so the per-minute rebuild stays cheap.
 */
internal fun estimateIsf(
    entries: DashboardEntries,
    cgm: List<Measurement>,
    now: Instant,
): Double? {
    val since = now.minus(Duration.ofDays(30))
    val result = org.universalcgm.core.model.InsulinSensitivityEstimator.estimate(
        doses = entries.doses.filter { it.injectedAt >= since },
        meals = entries.meals.filter { it.eatenAt >= since },
        glucose = cgm.filter { it.measuredAt >= since },
        now = now,
    )
    return result.medianIsfMgDl ?: result.reference1800
}

private fun buildGlucoseAdvice(
    i: DashboardInputs,
    cgmSorted: List<Measurement>,
    englishAdvice: Boolean,
    isfMgDl: Double?,
): org.universalcgm.core.model.GlucoseAdvice.Advice {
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
    )
}

private fun buildKetoneAdvice(
    i: DashboardInputs,
    englishAdvice: Boolean,
): org.universalcgm.core.model.GlucoseAdvice.Advice? {
    val lastKetones = i.entries.ketones.maxByOrNull { it.at }
    val ageMin = lastKetones?.let { Duration.between(it.at, i.now).toMinutes() }
    return org.universalcgm.core.model.KetoneAdvice.advise(
        ketonesMmolL = lastKetones?.valueMmolL,
        minutesSinceKetones = ageMin,
        glucoseMgDl = i.persisted
            .filter { it.sourceType == MeasurementSource.CGM && it.measuredAt <= i.now }
            .maxByOrNull { it.measuredAt }?.valueMgDl,
        english = englishAdvice,
    )
}

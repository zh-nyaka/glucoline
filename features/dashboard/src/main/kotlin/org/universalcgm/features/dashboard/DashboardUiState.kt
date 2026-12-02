package org.universalcgm.features.dashboard

import org.universalcgm.core.charts.ChartModel
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.SensorWear
import java.time.Instant

/**
 * The dashboard's one UI snapshot: latest values, trend, TIR/HbA1c, the advice banners, the
 * sensor wear countdown and the chart model — everything the screen renders. Built from
 * [DashboardInputs] by [buildDashboardState].
 */
data class DashboardUiState(
    val now: Instant,
    /**
     * Where glucose is heading, 5-min points (owner request 2026-12-01): from the newest CGM
     * value with the boluses on board, the meals absorbing, the basal drift and the learned
     * corrections. Empty without a fresh CGM value or coefficients.
     */
    val forecast: List<Pair<Instant, Double>> = emptyList(),
    /** How far ahead the chart may be dragged ([frontEdge]); now when nothing is ahead. */
    val frontEdge: Instant? = null,
    val unit: GlucoseUnit,
    val window: TimeWindow,
    val selectedSources: Set<MeasurementSource>,
    val demoMode: Boolean,
    val latestManual: Measurement?,
    /** Latest CGM value (research driver, unverified/uncalibrated quality included). */
    val latestCgm: Measurement?,
    /** Libre-style arrow from the last CGM points. */
    val cgmTrend: org.universalcgm.core.model.TrendDirection?,
    /** Time in Range over the selected window (CGM samples only). */
    val timeInRange: org.universalcgm.core.charts.TimeInRangeStats?,
    /** Estimated HbA1c from the mean glucose over the same window (owner 2026-11-26). */
    val hbA1c: Double?,
    /** Meal-timing hint for the top banner (owner request 2026-11-26). */
    val advice: org.universalcgm.core.model.GlucoseAdvice.Advice,
    /** Bolus now → eat in, per carb speed (the injection dialog); null without fresh CGM. */
    val mealWaitsNow: Map<org.universalcgm.core.model.CarbKind, Int>? = null,
    /** The last bolus if ≤ 90 min ago — the meal dialog counts «when to eat» from it. */
    val recentBolus: org.universalcgm.core.model.InsulinDose? = null,
    /** Sensor wear countdown (research CGM driver only). */
    val sensorWear: SensorWear?,
    /** True while the chart is panned away from "now" (owner request 2026-11-26). */
    val chartPanned: Boolean,
    /** Insulin + carb action curves; time axis synchronized with [chart] (owner 2026-11-26). */
    val overlay: org.universalcgm.core.charts.ActivityOverlay?,
    /** True when the curves are drawn ON the glucose chart instead of lanes below. */
    val curvesOnGlucoseChart: Boolean,
    /** Legend lines: every curve visible in the window (owner: "условные обозначения подписаны"). */
    val overlayLegend: List<org.universalcgm.core.charts.ActivityCurve>,
    /** Target range for the chart band (owner request 2026-11-27), mg/dL. */
    val targetLowMgDl: Double? = null,
    val targetHighMgDl: Double? = null,
    /** Glucose chart plot height, dp (owner request 2026-11-28: setting in Настройки). */
    val chartHeightDp: Int = 220,
    /** Workouts whose span intersects the visible window (owner request 2026-11-28). */
    val workouts: List<org.universalcgm.core.model.Workout> = emptyList(),
    val chart: ChartModel,
)

/** All user-recorded entries (doses, meals, workouts) combined for the build. */
data class DashboardEntries(
    val doses: List<org.universalcgm.core.model.InsulinDose>,
    val meals: List<org.universalcgm.core.model.CarbMeal>,
    val workouts: List<org.universalcgm.core.model.Workout>,
    /** «Моя еда» — a recent meal of a measured dish is predicted on its own curve (owner 2026-12-01). */
    val foods: List<org.universalcgm.core.model.MyFood> = emptyList(),
)

/** Everything the state is built from — see [DashboardViewModel] for the sources. */
data class DashboardInputs(
    val persisted: List<Measurement>,
    val unit: GlucoseUnit,
    val demoMode: Boolean,
    val window: TimeWindow,
    val selected: Set<MeasurementSource>,
    val windowEnd: Instant?,
    val merged: Boolean,
    val targetLow: Double,
    val targetHigh: Double,
    val chartHeightDp: Int,
    /** Y-axis top, mg/dL; null = automatic (owner request 2026-11-30). */
    val chartTopMgDl: Double? = null,
    /** The default bolus insulin (Настройки) — sets the «ешь через» wait (owner 2026-11-30). */
    val bolusInsulinId: String? = null,
    /** The pen's step, U ([org.universalcgm.core.model.DoseStep]). */
    val doseStep: Double = org.universalcgm.core.model.DoseStep.DEFAULT,
    val now: Instant,
    val sensorWear: SensorWear?,
    val entries: DashboardEntries,
)

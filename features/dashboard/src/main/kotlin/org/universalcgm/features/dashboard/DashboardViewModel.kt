package org.universalcgm.features.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import org.universalcgm.core.charts.ChartModel
import org.universalcgm.core.charts.ChartModelBuilder
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.SensorWear
import org.universalcgm.core.charts.TimeInRange
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.drivers.demo.DemoGlucoseGenerator
import java.time.Clock
import java.time.Duration
import java.time.Instant

data class DashboardUiState(
    val now: Instant,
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
    /** Ketoacidosis banner for the latest blood-ketone measurement (owner 2026-11-28). */
    val ketoneAdvice: org.universalcgm.core.model.GlucoseAdvice.Advice?,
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

class DashboardViewModel(
    private val repository: MeasurementRepository,
    settings: SettingsRepository,
    private val demo: DemoGlucoseGenerator,
    private val clock: Clock,
    tickMillis: Long = 60_000,
    /** Research builds feed the sensor wear countdown; standard builds pass nothing. */
    sensorWear: kotlinx.coroutines.flow.Flow<SensorWear?> = kotlinx.coroutines.flow.flowOf(null),
    /** Insulin injections to draw as action curves (owner feature 2026-11-26). */
    private val insulinDoses: org.universalcgm.core.database.InsulinDoseRepository? = null,
    /** Carb meals to draw as absorption curves (owner feature 2026-11-26). */
    private val carbMeals: org.universalcgm.core.database.CarbMealRepository? = null,
    /** The user's default insulins for the injection dialog. */
    private val insulinSelection: org.universalcgm.core.database.InsulinSelectionStore? = null,
    /** The workout history for the chart bands + advice engine (TD1 system 05). */
    private val workouts: org.universalcgm.core.database.WorkoutRepository? = null,
    /** Blood-ketone measurements (owner request 2026-11-28). */
    private val ketones: org.universalcgm.core.database.KetoneRepository? = null,
    /** True when the app language is English — the advice text follows it. */
    private val englishAdvice: Boolean = false,
) : ViewModel() {
    private val window = MutableStateFlow(TimeWindow.H24)
    private val selected = MutableStateFlow(setOf(MeasurementSource.MANUAL_METER, MeasurementSource.DEMO, MeasurementSource.CGM))

    /** Owner request 2026-11-26: draw insulin/carb curves ON the glucose chart. */
    private val curvesOnGlucoseChart = MutableStateFlow(insulinSelection?.mergeCharts() ?: false)

    /** Basal test: the start time of the active session (null = not running). */
    val basalTest = MutableStateFlow<Instant?>(null)

    /**
     * Right edge of the chart; null = "now" (live). Horizontal chart dragging pans back in
     * time (owner request 2026-11-26); selecting a window resets to live.
     */
    private val windowEnd = MutableStateFlow<Instant?>(null)

    /** Re-evaluated every minute so gaps grow and ages update; nothing is ever shown as "live". */
    private val now: Flow<Instant> = flow {
        while (true) {
            emit(clock.instant())
            delay(tickMillis)
        }
    }

    private data class WindowSel(
        val window: TimeWindow,
        val selected: Set<MeasurementSource>,
        val windowEnd: Instant?,
        val merged: Boolean,
    )

    /** All user-recorded entries (doses, meals, workouts, ketones) combined for stage two. */
    private data class Entries(
        val doses: List<org.universalcgm.core.model.InsulinDose>,
        val meals: List<org.universalcgm.core.model.CarbMeal>,
        val workouts: List<org.universalcgm.core.model.Workout>,
        val ketones: List<org.universalcgm.core.model.KetoneMeasurement>,
    )

    private val entriesFlow = combine(
        insulinDoses?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()),
        carbMeals?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()),
        workouts?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()),
        ketones?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()),
    ) { doses, meals, workoutList, ketoneList -> Entries(doses, meals, workoutList, ketoneList) }

    /** now / wear / entries, combined for the second stage. */
    private val nowFlow = combine(
        now,
        sensorWear,
        entriesFlow,
    ) { t, wear, entries -> Tuple4(t, wear, entries) }

    private data class Tuple4(
        val t: Instant,
        val wear: SensorWear?,
        val entries: Entries,
    )

    private val inputs = combine(
        combine(repository.observeAll(), settings.settings) { all, s -> all to s },
        combine(window, selected, windowEnd, curvesOnGlucoseChart) { w, sel, wEnd, merged -> WindowSel(w, sel, wEnd, merged) },
        nowFlow,
    ) { (all, s), ws, tuple ->
        Inputs(
            all, s.unit, s.demoMode, ws.window, ws.selected, ws.windowEnd, ws.merged,
            s.targetLowMgDl, s.targetHighMgDl, s.chartHeightDp, tuple.t, tuple.wear, tuple.entries,
        )
    }

    val state: StateFlow<DashboardUiState?> = flow {
        inputs.collect { emit(build(it)) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun selectWindow(w: TimeWindow) {
        window.value = w
        windowEnd.value = null
    }

    /** Positive millis pan the chart further into the past; clamped, never into the future. */
    fun panChartBy(deltaMillis: Long) {
        if (deltaMillis == 0L) return
        val now = clock.instant()
        val current = windowEnd.value ?: now
        val target = current.minusMillis(deltaMillis)
        val floor = now.minus(java.time.Duration.ofDays(400))
        windowEnd.value = when {
            target >= now -> now
            target <= floor -> floor
            else -> target
        }
    }

    /** Calendar-style paging: jump the whole window back/forward by its duration. */
    fun pageChart(forward: Boolean) {
        val now = clock.instant()
        val current = windowEnd.value ?: now
        val step = window.value.duration
        val target = if (forward) current.plus(step) else current.minus(step)
        val floor = now.minus(java.time.Duration.ofDays(400))
        windowEnd.value = when {
            target >= now -> now
            target <= floor -> floor
            else -> target
        }
    }

    /** Back to the live edge after panning. */
    fun resetChartToNow() {
        windowEnd.value = null
    }

    fun toggleSource(source: MeasurementSource) {
        selected.update { if (source in it) it - source else it + source }
    }

    private data class Inputs(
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
        val now: Instant,
        val sensorWear: SensorWear?,
        val entries: Entries,
    )

    /** Libre-style arrow from the last CGM measurements: ≥3 min apart, within 15 min. */
    private fun cgmTrend(sorted: List<Measurement>, now: Instant): org.universalcgm.core.model.TrendDirection? {
        if (sorted.size < 2) return null
        val newest = sorted.last()
        val baseline = sorted.dropLast(1).lastOrNull { m ->
            val minutes = java.time.Duration.between(m.measuredAt, newest.measuredAt).toMillis() / 60_000.0
            minutes in 3.0..15.0
        } ?: sorted.first()
        val minutes = java.time.Duration.between(baseline.measuredAt, newest.measuredAt).toMillis() / 60_000.0
        if (minutes < 3.0) return null
        return org.universalcgm.core.model.TrendDirection.fromRateMgDlPerMin((newest.valueMgDl - baseline.valueMgDl) / minutes)
    }

    private fun build(i: Inputs): DashboardUiState {
        val liveEnd = i.windowEnd ?: i.now
        // Owner request 2026-11-26: the chart must NOT end at "now" — it extends to the
        // end of still-active FOOD and BOLUS insulin action, so the tail is visible on
        // the plot itself. Basal is deliberately excluded: its 20–42 h span would
        // flatten short windows.
        val tailEnd = if (i.windowEnd == null) {
            // Owner request 2026-11-26: the chart must show the END of insulin and food
            // action — basal included, but the tail is capped at 12 h (Tresiba's 42 h
            // would flatten any window).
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
            // The left edge stays anchored to the LIVE window — the tail extension must
            // never slide the view into the future (owner 2026-11-26).
            start = liveEnd.minus(i.window.duration),
        )
        // One synchronized time axis (owner request 2026-11-26): the action curves share
        // the glucose chart's domain; the tails clip at the window edge, and the full
        // peak/end times live in the legend lines.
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
        // Owner request 2026-11-28: workouts whose span intersects the visible window
        // become tinted bands on the chart (характер — цвет, длительность — ширина).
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
            latestCgm = i.persisted.filter { it.sourceType == MeasurementSource.CGM && it.measuredAt <= i.now }
                .maxByOrNull { it.measuredAt },
            cgmTrend = cgmTrend(i.persisted.filter { it.sourceType == MeasurementSource.CGM && it.measuredAt <= i.now }
                .sortedBy { it.measuredAt }, i.now),
            timeInRange = TimeInRange.compute(
                i.persisted.filter {
                    it.sourceType == MeasurementSource.CGM &&
                        it.qualityStatus != org.universalcgm.core.model.QualityStatus.INVALID &&
                        // TIR stays on the LIVE window — the future tail (chart extension
                        // for insulin/food) has no samples and must not slide the band.
                        it.measuredAt >= liveEnd.minus(i.window.duration) && it.measuredAt <= liveEnd
                }.map { it.valueMgDl },
                i.targetLow,
                i.targetHigh,
            ),
            advice = run {
                val cgmSorted = i.persisted
                    .filter { it.sourceType == MeasurementSource.CGM && it.measuredAt <= i.now }
                    .sortedBy { it.measuredAt }
                val latestCgm = cgmSorted.lastOrNull()
                val ageMin = latestCgm?.let {
                    java.time.Duration.between(it.measuredAt, i.now).toMinutes()
                }
                // Trend: the rate between the newest CGM point and one 3-15 min back.
                val trend = latestCgm?.let { latest ->
                    val baseline = cgmSorted.dropLast(1).lastOrNull { m ->
                        val minutes = java.time.Duration.between(m.measuredAt, latest.measuredAt).toMillis() / 60_000.0
                        minutes in 3.0..15.0
                    } ?: cgmSorted.firstOrNull()
                    if (baseline != null) {
                        val minutes = java.time.Duration.between(baseline.measuredAt, latest.measuredAt).toMillis() / 60_000.0
                        if (minutes >= 3.0) (latest.valueMgDl - baseline.valueMgDl) / minutes else null
                    } else {
                        null
                    }
                }
                val bolusDoses = i.entries.doses.filter { d ->
                    org.universalcgm.core.model.InsulinCatalog.byId(d.profileId)?.kind?.bolus == true
                }
                val lastBolus = bolusDoses.maxByOrNull { it.injectedAt }
                val bolusAgo = lastBolus?.let {
                    java.time.Duration.between(it.injectedAt, i.now).toMinutes()
                }
                val bolusPeaked = lastBolus?.let { bolus ->
                    org.universalcgm.core.model.InsulinCatalog.byId(bolus.profileId)?.let { profile ->
                        bolusAgo!! >= (profile.delayMinutes + profile.peakMinutes)
                    }
                } ?: true
                // Owner request 2026-11-28: the real bolus IOB (units) and an ISF
                // estimate feed the "enough insulin to reach target → wait, don't add"
                // branch of the advice.
                val iobUnits = bolusDoses.sumOf { d ->
                    val profile = org.universalcgm.core.model.InsulinCatalog.byId(d.profileId)
                        ?: return@sumOf 0.0
                    val minutes = java.time.Duration.between(d.injectedAt, i.now).toMinutes().toDouble()
                    org.universalcgm.core.model.InsulinAction.unitsOnBoard(profile, minutes, d.units)
                }
                val insulinEndsInMinutes = bolusDoses.mapNotNull { d ->
                    val profile = org.universalcgm.core.model.InsulinCatalog.byId(d.profileId)
                        ?: return@mapNotNull null
                    val remaining = (profile.delayMinutes + profile.durationMinutes) -
                        java.time.Duration.between(d.injectedAt, i.now).toMinutes()
                    if (remaining > 0) remaining else null
                }.maxOrNull()
                org.universalcgm.core.model.GlucoseAdvice.advise(
                    glucoseMgDl = latestCgm?.valueMgDl,
                    trendMgDlPerMin = trend,
                    minutesSinceGlucose = ageMin,
                    bolusMinutesAgo = bolusAgo,
                    bolusPeaked = bolusPeaked,
                    displayMmolL = i.unit == GlucoseUnit.MMOL_L,
                    lastWorkout = i.entries.workouts.maxByOrNull { it.at },
                    english = englishAdvice,
                    iobUnits = iobUnits,
                    isfMgDl = estimateIsf(i.entries, i.persisted, i.now),
                    targetHighMgDl = i.targetHigh,
                    insulinEndsInMinutes = insulinEndsInMinutes,
                )
            },
            ketoneAdvice = run {
                val lastKetones = i.entries.ketones.maxByOrNull { it.at }
                val ageMin = lastKetones?.let { java.time.Duration.between(it.at, i.now).toMinutes() }
                org.universalcgm.core.model.KetoneAdvice.advise(
                    ketonesMmolL = lastKetones?.valueMmolL,
                    minutesSinceKetones = ageMin,
                    glucoseMgDl = i.persisted
                        .filter { it.sourceType == MeasurementSource.CGM && it.measuredAt <= i.now }
                        .maxByOrNull { it.measuredAt }?.valueMgDl,
                    english = englishAdvice,
                )
            },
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

    // ---------------------------------------------------------------- insulin & carbs

    /** Default profile for a bolus/basal button: the matching Настройки choice (owner 2026-11-26). */
    fun insulinDefaultFor(bolus: Boolean): String? =
        if (bolus) {
            insulinSelection?.bolusId()
        } else {
            insulinSelection?.basalId()
        }

    /** True when insulin injections can be recorded (repository wired). */
    fun insulinEnabled(): Boolean = insulinDoses != null

    /** True when meals can be recorded. */
    fun carbsEnabled(): Boolean = carbMeals != null

    /** True when blood ketones can be recorded (owner request 2026-11-28). */
    fun ketonesEnabled(): Boolean = ketones != null

    /** Owner request 2026-11-26: insulin and glucose on ONE chart (checkbox in Настройки). */
    fun setCurvesOnGlucoseChart(merge: Boolean) {
        curvesOnGlucoseChart.value = merge
        insulinSelection?.setMergeCharts(merge)
    }

    /** Records an injection; [injectedAt] defaults to now when null (owner 2026-11-26). */
    fun addInsulinDose(profileId: String, units: Double, injectedAt: Instant? = null) {
        val repo = insulinDoses ?: return
        viewModelScope.launch {
            repo.save(
                org.universalcgm.core.model.InsulinDose(
                    id = java.util.UUID.randomUUID(),
                    injectedAt = injectedAt ?: clock.instant(),
                    profileId = profileId,
                    units = units,
                ),
            )
            insulinSelection?.setLastUsedId(profileId)
        }
    }

    fun deleteInsulinDose(id: java.util.UUID) {
        val repo = insulinDoses ?: return
        viewModelScope.launch { repo.delete(id) }
    }

    /** Records a workout for the chart band + advice engine (TD1 system 05). */
    fun recordWorkout(type: org.universalcgm.core.model.WorkoutType, durationMinutes: Int = 60) {
        val repo = workouts ?: return
        viewModelScope.launch {
            repo.save(
                org.universalcgm.core.model.Workout(
                    type = type,
                    at = clock.instant(),
                    durationMinutes = durationMinutes,
                ),
            )
        }
    }

    /** Records a blood-ketone measurement (owner request 2026-11-28). */
    fun addKetoneMeasurement(valueMmolL: Double, at: Instant? = null) {
        val repo = ketones ?: return
        viewModelScope.launch {
            repo.save(
                org.universalcgm.core.model.KetoneMeasurement(
                    id = java.util.UUID.randomUUID(),
                    at = at ?: clock.instant(),
                    valueMmolL = valueMmolL,
                ),
            )
        }
    }

    /**
     * ISF for the IOB-based advice (owner request 2026-11-28): the correction-test
     * median when the data has one, else the 1800-rule over the recorded TDD. Bounded
     * to the last 30 days so the per-minute rebuild stays cheap.
     */
    private fun estimateIsf(
        entries: Entries,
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

    // ---------------------------------------------------------------- basal rate test

    /**
     * Precondition check for starting a basal test (mySugr method). Returns a list of
     * unmet conditions (empty = ready to start).
     */
    fun basalTestPreconditions(): List<String> {
        val s: DashboardUiState = state.value ?: return listOf("нет данных")
        val cgm = s.latestCgm ?: return listOf("нет свежих данных CGM")
        val ageMin = Duration.between(cgm.measuredAt, clock.instant()).toMinutes()
        if (ageMin > 15) return listOf("данные CGM старше 15 минут")
        return org.universalcgm.core.model.BasalRateTest.checkPreconditions(
            glucoseMgDl = cgm.valueMgDl,
            trendMgDlPerMin = null,
            lastBolusMinutesAgo = null, // the latest bolus is checked by the advice engine
            lastMealMinutesAgo = null,  // same for meals
        )
    }

    /** Starts the basal test (returns false if preconditions fail). */
    fun startBasalTest(): Boolean {
        if (basalTestPreconditions().isNotEmpty()) return false
        basalTest.value = clock.instant()
        return true
    }

    /** Stops the test and analyzes the result. */
    fun stopBasalTest(): org.universalcgm.core.model.BasalRateTest.Result? {
        val start = basalTest.value ?: return null
        basalTest.value = null
        // CGM data lives in the chart series — extract it for the analysis.
        val chart = state.value?.chart ?: return null
        val cgm = chart.series
            .firstOrNull { it.source == MeasurementSource.CGM }
            ?.segments.orEmpty()
            .flatten()
            .map { p ->
                Measurement(
                    id = java.util.UUID.randomUUID(),
                    measuredAt = p.at,
                    measuredAtOffset = null,
                    receivedAt = p.at,
                    valueMgDl = p.valueMgDl,
                    sourceType = MeasurementSource.CGM,
                    sourceDriverId = "",
                    sessionRef = null,
                    qualityStatus = org.universalcgm.core.model.QualityStatus.UNVERIFIED,
                    trend = null,
                    note = null,
                )
            }
        return org.universalcgm.core.model.BasalRateTest.analyze(cgm, start, clock.instant())
    }

    fun cancelBasalTest() {
        basalTest.value = null
    }

    /**
     * Carb-ratio estimate for the meal dialog's protein/fat note (owner request
     * 2026-11-27): the correction-test median when the data has one, else 1800/TDD,
     * then the meal-analysis ratio through it. One-shot read, like HealthViewModel.
     */
    fun carbRatioEstimate(): Double? {
        val doses: List<org.universalcgm.core.model.InsulinDose> = insulinDoses?.let { repo ->
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(500) { repo.observeAll().firstOrNull() }
            } ?: emptyList()
        } ?: emptyList()
        val meals: List<org.universalcgm.core.model.CarbMeal> = carbMeals?.let { repo ->
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(500) { repo.observeAll().firstOrNull() }
            } ?: emptyList()
        } ?: emptyList()
        val cgm: List<org.universalcgm.core.model.Measurement> = kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(500) { repository.observeAll().firstOrNull() }
        } ?: emptyList()
        val isf = org.universalcgm.core.model.InsulinSensitivityEstimator
            .estimate(doses, meals, cgm, clock.instant()).medianIsfMgDl
            ?: org.universalcgm.core.model.CarbRatioEstimator.tdd(doses, clock.instant())
                .takeIf { it > 0 }?.let { 1800.0 / it }
            ?: return null
        return org.universalcgm.core.model.CarbRatioEstimator
            .estimate(meals, doses, cgm, isf, clock.instant())?.medianCarbRatio
    }

    /** Records a meal; [eatenAt] defaults to now when null. */
    fun addCarbMeal(carbsGrams: Double, kind: org.universalcgm.core.model.CarbKind, foodName: String?, eatenAt: Instant? = null, protein: Double = 0.0, fat: Double = 0.0) {
        val repo = carbMeals ?: return
        viewModelScope.launch {
            repo.save(
                org.universalcgm.core.model.CarbMeal(
                    id = java.util.UUID.randomUUID(),
                    eatenAt = eatenAt ?: clock.instant(),
                    carbsGrams = carbsGrams,
                    kind = kind,
                    foodName = foodName,
                    proteinGrams = protein,
                    fatGrams = fat,
                ),
            )
        }
    }

    fun deleteCarbMeal(id: java.util.UUID) {
        val repo = carbMeals ?: return
        viewModelScope.launch { repo.delete(id) }
    }
}

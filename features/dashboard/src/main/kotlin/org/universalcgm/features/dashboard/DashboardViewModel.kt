package org.universalcgm.features.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.database.CalculatorCoefficientStore
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.InsulinSelectionStore
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.MyFoodRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.database.WorkoutRepository
import org.universalcgm.core.database.calculatorTargetMgDl
import org.universalcgm.core.model.GlucoseBands
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.FoodResponseAnalyzer
import org.universalcgm.core.model.PersonalModel
import org.universalcgm.core.model.RecentCarbs
import org.universalcgm.core.model.SensorWear
import org.universalcgm.drivers.demo.DemoGlucoseGenerator
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The dashboard's presentation logic: combines the repository, the settings, the recorded
 * entries and a minute tick into [DashboardUiState], and owns the chart navigation
 * (window/pan/page), the source toggles and the basal-rate test session. The state is
 * BUILT by [buildDashboardState] ([SRP]); entries are RECORDED by [DashboardEntryRecorder].
 */
class DashboardViewModel(
    private val repository: MeasurementRepository,
    settings: SettingsRepository,
    private val demo: DemoGlucoseGenerator,
    private val clock: Clock,
    tickMillis: Long = 60_000,
    /** Research builds feed the sensor wear countdown; standard builds pass nothing. */
    sensorWear: Flow<SensorWear?> = flowOf(null),
    /** Insulin injections to draw as action curves (owner feature 2026-11-26). */
    private val insulinDoses: InsulinDoseRepository? = null,
    /** Carb meals to draw as absorption curves (owner feature 2026-11-26). */
    private val carbMeals: CarbMealRepository? = null,
    /** The user's default insulins for the injection dialog. */
    private val insulinSelection: InsulinSelectionStore? = null,
    /** The workout history for the chart bands + advice engine (TD1 system 05). */
    private val workouts: WorkoutRepository? = null,
    /** True when the app language is English — the advice text follows it. */
    private val englishAdvice: Boolean = false,
    /** Typed УК/ФЧИ and band factors from the calculator — they win over the learned ones. */
    private val coefficients: CalculatorCoefficientStore? = null,
    private val myFoods: MyFoodRepository? = null,
    /** A newly saved finger-stick value — research builds turn it into a calibration pair. */
    private val onMeterSaved: ((Double) -> Unit)? = null,
    /** The forecast & advice log (owner request 2026-12-02); null = not logged. */
    private val adviceLog: org.universalcgm.core.database.AdviceLogStore? = null,
) : ViewModel() {
    private val window = MutableStateFlow(TimeWindow.H24)
    private val selected = MutableStateFlow(setOf(MeasurementSource.MANUAL_METER, MeasurementSource.DEMO, MeasurementSource.CGM))

    /** Owner request 2026-11-26: draw insulin/carb curves ON the glucose chart. */
    private val curvesOnGlucoseChart = MutableStateFlow(insulinSelection?.mergeCharts() ?: false)

    /** Basal test: the session controller (start time inside, null = not running). */
    private val basalTestSession = BasalTestSession(
        start = MutableStateFlow<Instant?>(null),
        state = { state.value },
        clock = clock,
    )
    val basalTest: MutableStateFlow<Instant?> get() = basalTestSession.start

    /**
     * Right edge of the chart; null = "now" (live). Horizontal chart dragging pans back in
     * time (owner request 2026-11-26); selecting a window resets to live.
     */
    private val windowEnd = MutableStateFlow<Instant?>(null)

    /** The chart viewport: the selected window plus the panned right edge. */
    // Dragging ahead stops at the front edge of the latest built state (owner 2026-12-01).
    private val viewport = ChartViewport(window, windowEnd, clock) { state.value?.frontEdge }

    /** Re-evaluated every minute so gaps grow and ages update; nothing is ever shown as "live". */
    private val now: Flow<Instant> = flow {
        while (true) {
            emit(clock.instant())
            delay(tickMillis)
        }
    }

    private val estimates = DashboardEstimates(repository, insulinDoses, carbMeals, clock)

    private val recorder = DashboardEntryRecorder(
        scope = viewModelScope,
        clock = clock,
        insulinDoses = insulinDoses,
        carbMeals = carbMeals,
        workouts = workouts,
        insulinSelection = insulinSelection,
    )

    private val entries = combine(
        insulinDoses?.observeAll() ?: flowOf(emptyList<org.universalcgm.core.model.InsulinDose>()),
        carbMeals?.observeAll() ?: flowOf(emptyList<org.universalcgm.core.model.CarbMeal>()),
        workouts?.observeAll() ?: flowOf(emptyList<org.universalcgm.core.model.Workout>()),
        myFoods?.observeAll() ?: flowOf(emptyList<org.universalcgm.core.model.MyFood>()),
    ) { doses, meals, workoutList, foods ->
        DashboardEntries(doses, meals, workoutList, foods)
    }

    private data class WindowSel(
        val window: TimeWindow,
        val selected: Set<MeasurementSource>,
        val windowEnd: Instant?,
        val merged: Boolean,
    )

    private data class SettingsSel(
        val unit: org.universalcgm.core.model.GlucoseUnit,
        val demoMode: Boolean,
        val targetLow: Double,
        val targetHigh: Double,
        val chartHeightDp: Int,
        val chartTopMgDl: Double?,
        val calculatorTargetMgDl: Double,
    )

    private val inputs = combine(
        combine(
            repository.observeAll(),
            settings.settings,
        ) { all, s ->
            SettingsSel(s.unit, s.demoMode, s.targetLowMgDl, s.targetHighMgDl, s.chartHeightDp, s.chartTopMgDl, s.calculatorTargetMgDl) to all
        },
        combine(window, selected, windowEnd, curvesOnGlucoseChart) { w, sel, wEnd, merged ->
            WindowSel(w, sel, wEnd, merged)
        },
        combine(now, sensorWear, entries) { t, wear, e -> Triple(t, wear, e) },
    ) { (settingsSel, all), ws, stage2 ->
        DashboardInputs(
            persisted = all,
            unit = settingsSel.unit,
            demoMode = settingsSel.demoMode,
            window = ws.window,
            selected = ws.selected,
            windowEnd = ws.windowEnd,
            merged = ws.merged,
            targetLow = settingsSel.targetLow,
            targetHigh = settingsSel.targetHigh,
            chartHeightDp = settingsSel.chartHeightDp,
            chartTopMgDl = settingsSel.chartTopMgDl,
            bolusInsulinId = insulinSelection?.bolusId(),
            doseStep = insulinSelection?.doseStep() ?: org.universalcgm.core.model.DoseStep.DEFAULT,
            now = stage2.first,
            sensorWear = stage2.second,
            entries = stage2.third,
        ) to settingsSel.calculatorTargetMgDl
    }

    val state: StateFlow<DashboardUiState?> = flow {
        inputs.collect { (ticked, target) ->
            // «Now» is the minute tick — but a new value (NFC scan, meter entry) arrives
            // between ticks and must show above the chart at once, not up to a minute later
            // (owner request 2026-12-01: «после nfc скана или калибровки — то значение»).
            val i = ticked.copy(now = maxOf(ticked.now, clock.instant()))
            val learned = learned(i)
            val built = buildDashboardState(
                i,
                demo,
                englishAdvice,
                learned.isfMgDl,
                AdviceModel(learned.coefficients, learned.model.drift, target, learned.dishes, learned.model.forecastFactors),
            )
            logForecast(built)
            emit(built)
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var lastLogged: Instant? = null

    /**
     * Saves the Home forecast and advice every [org.universalcgm.core.model.AdviceLog.DASHBOARD_EVERY_MIN]
     * — only from a fresh CGM value, never in demo mode.
     */
    private fun logForecast(s: DashboardUiState) {
        val log = adviceLog ?: return
        if (s.demoMode || s.forecast.size < 2) return
        val at = s.forecast.first().first
        val cgmAge = s.latestCgm?.let { Duration.between(it.measuredAt, at).toMinutes() } ?: return
        if (cgmAge > FRESH_CGM_MIN) return
        if (lastLogged?.let { Duration.between(it, at).toMinutes() < org.universalcgm.core.model.AdviceLog.DASHBOARD_EVERY_MIN } == true) return
        lastLogged = at
        val predicted = s.forecast
            .associate { (t, v) -> Duration.between(at, t).toMinutes().toInt() to v }
            .filterKeys { it in org.universalcgm.core.model.AdviceLog.HORIZONS }
        val entry = org.universalcgm.core.model.AdviceLogEntry(
            at, org.universalcgm.core.model.AdviceLogEntry.Source.DASHBOARD, s.forecast.first().second, predicted,
            advice = "${s.advice.kind}: ${s.advice.text}".take(300),
        )
        viewModelScope.launch { log.append(entry) }
    }

    /** What the advice learned from the records: the model, the coefficients in use, the recent dishes. */
    private class Learned(
        val at: Instant,
        val entries: DashboardEntries,
        val model: PersonalModel,
        val isfMgDl: Double?,
        val coefficients: org.universalcgm.core.model.GlucoseCoefficients?,
        val dishes: List<FoodResponseAnalyzer.Response>,
    )

    private var learnedCache: Learned? = null
    private val LEARNED_TTL: Duration = Duration.ofMinutes(15)

    /**
     * The learned model (owner 2026-12-01) — weeks of records, so rebuilt at most every
     * [LEARNED_TTL] or when an entry changes, not on every minute tick. Typed УК/ФЧИ and
     * band factors win over the learned ones; only dishes eaten in the last hours are
     * analysed — the others don't touch the prediction.
     */
    private fun learned(i: DashboardInputs): Learned {
        learnedCache?.let { if (it.entries === i.entries && Duration.between(it.at, i.now) < LEARNED_TTL) return it }
        val since = i.now.minus(Duration.ofDays(30))
        val cgm = i.persisted.filter { it.measuredAt >= since }
        val meals = i.entries.meals.filter { it.eatenAt >= since }
        val doses = i.entries.doses.filter { it.injectedAt >= since }
        val typedIsf = coefficients?.isfMgDl()
        val typedCr = coefficients?.carbRatio()
        val typedBands = GlucoseBands.BANDS.indices.map { coefficients?.bandFactor(it) }
        val model = PersonalModel.learn(
            cgm, meals, doses, i.entries.workouts.filter { it.at >= since }, ZoneId.systemDefault(), i.now,
            typedIsf, typedCr, typedBands,
        )
        val coeffs = model.coefficients(typedIsfMgDl = typedIsf, typedCarbRatio = typedCr, typedBandFactors = typedBands)
        val recent = meals.filter { Duration.between(it.eatenAt, i.now).toMinutes() in -RecentCarbs.AHEAD_MIN..RecentCarbs.HOURS * 60 }
        val dishes = if (coeffs == null) emptyList() else i.entries.foods
            .filter { f -> recent.any(f::matches) }
            .map { FoodResponseAnalyzer.analyze(it, meals, doses, cgm, coeffs::isfAt, i.now, model.drift, model.forecastFactors::profile) }
        return Learned(i.now, i.entries, model, typedIsf ?: model.isfMgDl, coeffs, dishes).also { learnedCache = it }
    }

    // ---------------------------------------------------------------- chart navigation

    fun selectWindow(w: TimeWindow) = viewport.select(w)
    fun panChartBy(deltaMillis: Long) = viewport.panBy(deltaMillis)
    fun pageChart(forward: Boolean) = viewport.page(forward)
    fun resetChartToNow() = viewport.resetToNow()

    fun toggleSource(source: MeasurementSource) {
        selected.update { if (source in it) it - source else it + source }
    }

    // ---------------------------------------------------------------- entries (delegated)

    fun insulinDefaultFor(bolus: Boolean): String? = recorder.insulinDefaultFor(bolus)

    fun insulinEnabled(): Boolean = insulinDoses != null

    fun carbsEnabled(): Boolean = carbMeals != null

    /** Owner request 2026-11-26: insulin and glucose on ONE chart (checkbox in Настройки). */
    fun setCurvesOnGlucoseChart(merge: Boolean) {
        curvesOnGlucoseChart.value = merge
        insulinSelection?.setMergeCharts(merge)
    }

    /** «+ Замер глюкометром» (owner request 2026-12-01): a finger-stick value, now. */
    fun addMeterReading(mgDl: Double) {
        val now = clock.instant()
        viewModelScope.launch {
            repository.save(
                org.universalcgm.core.model.Measurement(
                    id = UUID.randomUUID(),
                    measuredAt = now,
                    measuredAtOffset = ZoneId.systemDefault().rules.getOffset(now),
                    receivedAt = now,
                    valueMgDl = mgDl,
                    sourceType = MeasurementSource.MANUAL_METER,
                    sourceDriverId = org.universalcgm.core.model.Measurement.MANUAL_DRIVER_ID,
                    qualityStatus = org.universalcgm.core.model.QualityStatus.UNVERIFIED,
                ),
            )
            onMeterSaved?.invoke(mgDl)
        }
    }

    fun addInsulinDose(profileId: String, units: Double, injectedAt: Instant? = null) =
        recorder.addInsulinDose(profileId, units, injectedAt)

    fun deleteInsulinDose(id: UUID) = recorder.deleteInsulinDose(id)

    fun recordWorkout(type: org.universalcgm.core.model.WorkoutType, durationMinutes: Int = 60, at: java.time.Instant? = null) =
        recorder.recordWorkout(type, durationMinutes, at)

    fun addCarbMeal(
        carbsGrams: Double,
        kind: org.universalcgm.core.model.CarbKind,
        foodName: String?,
        eatenAt: Instant? = null,
        protein: Double = 0.0,
        fat: Double = 0.0,
    ) = recorder.addCarbMeal(carbsGrams, kind, foodName, eatenAt, protein, fat)

    fun deleteCarbMeal(id: UUID) = recorder.deleteCarbMeal(id)

    // ---------------------------------------------------------------- estimates

    /** Carb ratio for the meal dialog — the SAVED value from the calculator wins (owner
     *  report 2026-12-16: «не синхронизированы коэффициенты»), then the estimate. */
    fun carbRatioEstimate(): Double? = coefficients?.carbRatio() ?: estimates.carbRatio()

    // ---------------------------------------------------------------- basal rate test

    /** Preconditions for the basal test — see [BasalTestSession.preconditions]. */
    fun basalTestPreconditions(english: Boolean = false): List<String> = basalTestSession.preconditions(english)

    /** Starts the basal test (returns false if preconditions fail). */
    fun startBasalTest(): Boolean = basalTestSession.start()

    /** Stops the test and analyzes the result. */
    fun stopBasalTest(): org.universalcgm.core.model.BasalRateTest.Result? = basalTestSession.stop()

    fun cancelBasalTest() {
        basalTestSession.cancel()
    }
}

/** A forecast from an older CGM value is not logged. */
private const val FRESH_CGM_MIN = 15L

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
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.InsulinSelectionStore
import org.universalcgm.core.database.KetoneRepository
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.database.WorkoutRepository
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.SensorWear
import org.universalcgm.drivers.demo.DemoGlucoseGenerator
import java.time.Clock
import java.time.Instant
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
    /** Blood-ketone measurements (owner request 2026-11-28). */
    private val ketones: KetoneRepository? = null,
    /** True when the app language is English — the advice text follows it. */
    private val englishAdvice: Boolean = false,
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
    private val viewport = ChartViewport(window, windowEnd, clock)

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
        ketones = ketones,
        insulinSelection = insulinSelection,
    )

    private val entries = combine(
        insulinDoses?.observeAll() ?: flowOf(emptyList<org.universalcgm.core.model.InsulinDose>()),
        carbMeals?.observeAll() ?: flowOf(emptyList<org.universalcgm.core.model.CarbMeal>()),
        workouts?.observeAll() ?: flowOf(emptyList<org.universalcgm.core.model.Workout>()),
        ketones?.observeAll() ?: flowOf(emptyList<org.universalcgm.core.model.KetoneMeasurement>()),
    ) { doses, meals, workoutList, ketoneList ->
        DashboardEntries(doses, meals, workoutList, ketoneList)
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
    )

    private val inputs = combine(
        combine(
            repository.observeAll(),
            settings.settings,
        ) { all, s ->
            SettingsSel(s.unit, s.demoMode, s.targetLowMgDl, s.targetHighMgDl, s.chartHeightDp) to all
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
            now = stage2.first,
            sensorWear = stage2.second,
            entries = stage2.third,
        )
    }

    val state: StateFlow<DashboardUiState?> = flow {
        inputs.collect { i ->
            emit(
                buildDashboardState(
                    i,
                    demo,
                    englishAdvice,
                    estimateIsf(i.entries, i.persisted, i.now),
                ),
            )
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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

    fun ketonesEnabled(): Boolean = ketones != null

    /** Owner request 2026-11-26: insulin and glucose on ONE chart (checkbox in Настройки). */
    fun setCurvesOnGlucoseChart(merge: Boolean) {
        curvesOnGlucoseChart.value = merge
        insulinSelection?.setMergeCharts(merge)
    }

    fun addInsulinDose(profileId: String, units: Double, injectedAt: Instant? = null) =
        recorder.addInsulinDose(profileId, units, injectedAt)

    fun deleteInsulinDose(id: UUID) = recorder.deleteInsulinDose(id)

    fun recordWorkout(type: org.universalcgm.core.model.WorkoutType, durationMinutes: Int = 60) =
        recorder.recordWorkout(type, durationMinutes)

    fun addKetoneMeasurement(valueMmolL: Double, at: Instant? = null) =
        recorder.addKetoneMeasurement(valueMmolL, at)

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

    /** Carb ratio for the meal dialog — see [DashboardEstimates.carbRatio]. */
    fun carbRatioEstimate(): Double? = estimates.carbRatio()

    // ---------------------------------------------------------------- basal rate test

    /** Preconditions for the basal test — see [BasalTestSession.preconditions]. */
    fun basalTestPreconditions(): List<String> = basalTestSession.preconditions()

    /** Starts the basal test (returns false if preconditions fail). */
    fun startBasalTest(): Boolean = basalTestSession.start()

    /** Stops the test and analyzes the result. */
    fun stopBasalTest(): org.universalcgm.core.model.BasalRateTest.Result? = basalTestSession.stop()

    fun cancelBasalTest() {
        basalTestSession.cancel()
    }
}

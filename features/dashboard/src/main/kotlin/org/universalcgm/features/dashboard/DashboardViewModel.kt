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
    /** Sensor wear countdown (research CGM driver only). */
    val sensorWear: SensorWear?,
    /** True while the chart is panned away from "now" (owner request 2026-11-26). */
    val chartPanned: Boolean,
    val chart: ChartModel,
)

class DashboardViewModel(
    repository: MeasurementRepository,
    settings: SettingsRepository,
    private val demo: DemoGlucoseGenerator,
    private val clock: Clock,
    tickMillis: Long = 60_000,
    /** Research builds feed the sensor wear countdown; standard builds pass nothing. */
    sensorWear: kotlinx.coroutines.flow.Flow<SensorWear?> = kotlinx.coroutines.flow.flowOf(null),
) : ViewModel() {
    private val window = MutableStateFlow(TimeWindow.H24)
    private val selected = MutableStateFlow(setOf(MeasurementSource.MANUAL_METER, MeasurementSource.DEMO, MeasurementSource.CGM))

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

    private data class Group1(
        val all: List<Measurement>,
        val unit: GlucoseUnit,
        val demoMode: Boolean,
        val window: TimeWindow,
        val selected: Set<MeasurementSource>,
        val windowEnd: Instant?,
    )

    private val inputs = combine(
        combine(repository.observeAll(), settings.settings, window, selected, windowEnd) { all, s, w, sel, wEnd ->
            Group1(all, s.unit, s.demoMode, w, sel, wEnd)
        },
        combine(now, sensorWear) { t, wear -> t to wear },
    ) { g, (t, wear) ->
        Inputs(g.all, g.unit, g.demoMode, g.window, g.selected, g.windowEnd, t, wear)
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
        val now: Instant,
        val sensorWear: SensorWear?,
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
        val chartEnd = i.windowEnd ?: i.now
        val demoData = if (i.demoMode) demo.series(i.now.minus(TimeWindow.D7.duration), i.now) else emptyList()
        val visibleSources = if (i.demoMode) i.selected else i.selected - MeasurementSource.DEMO
        val chart = ChartModelBuilder.build(i.persisted + demoData, i.window, i.now, i.unit, visibleSources, end = chartEnd)
        return DashboardUiState(
            now = i.now,
            unit = i.unit,
            window = i.window,
            selectedSources = i.selected,
            demoMode = i.demoMode,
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
                        it.measuredAt >= chartEnd.minus(i.window.duration) && it.measuredAt <= chartEnd
                }.map { it.valueMgDl },
            ),
            sensorWear = i.sensorWear,
            chartPanned = i.windowEnd != null,
            chart = chart,
        )
    }
}

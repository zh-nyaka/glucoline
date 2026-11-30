package org.universalcgm.features.dashboard

import kotlinx.coroutines.flow.MutableStateFlow
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The basal-rate test session (the mySugr method, owner feature 2026-11-26): checks the
 * start preconditions, holds the session start time and analyzes the CGM series when the
 * user stops it. Owns only the session state — the CGM data comes from the built
 * [DashboardUiState]'s chart.
 */
internal class BasalTestSession(
    val start: MutableStateFlow<Instant?>,
    private val state: () -> DashboardUiState?,
    private val clock: Clock,
) {
    /**
     * Precondition check. Returns a list of unmet conditions (empty = ready to start).
     */
    fun preconditions(): List<String> {
        val s: DashboardUiState = state() ?: return listOf("нет данных")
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

    /** Starts the test (returns false if preconditions fail). */
    fun start(): Boolean {
        if (preconditions().isNotEmpty()) return false
        start.value = clock.instant()
        return true
    }

    /** Stops the test and analyzes the result. */
    fun stop(): org.universalcgm.core.model.BasalRateTest.Result? {
        val startAt = start.value ?: return null
        start.value = null
        // CGM data lives in the chart series — extract it for the analysis.
        val chart = state()?.chart ?: return null
        val cgm = chart.series
            .firstOrNull { it.source == MeasurementSource.CGM }
            ?.segments.orEmpty()
            .flatten()
            .map { p ->
                Measurement(
                    id = UUID.randomUUID(),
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
        return org.universalcgm.core.model.BasalRateTest.analyze(cgm, startAt, clock.instant())
    }

    fun cancel() {
        start.value = null
    }
}

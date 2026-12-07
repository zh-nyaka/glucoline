package org.universalcgm.features.health

import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinDose
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * The Health tab's basal-rate test session (the mySugr method, owner request 2026-11-27):
 * checks the start preconditions against the latest data, holds the session start time and
 * analyzes the CGM series on stop. Owns only the session state — data comes from the
 * ViewModel's providers.
 */
internal class HealthBasalSession(
    private val glucose: () -> Double?,
    private val trend: () -> Double?,
    private val doses: () -> List<InsulinDose>,
    private val meals: () -> List<CarbMeal>,
    private val cgm: () -> List<Measurement>,
    private val clock: Clock,
) {
    /** The session start time; null = not running. */
    var startAt: Instant? = null
        private set

    /** Unmet start conditions (empty = ready); [english] picks the wording (owner 2026-12-07). */
    fun preconditions(english: Boolean = false): List<String> {
        val glucose = glucose() ?: return listOf(if (english) "no CGM data" else "нет данных CGM")
        val bolusAgo = doses()
            .filter { org.universalcgm.core.model.InsulinCatalog.byId(it.profileId)?.kind?.bolus == true }
            .maxByOrNull { it.injectedAt }
            ?.let { Duration.between(it.injectedAt, clock.instant()).toMinutes() }
        val mealAgo = meals().maxByOrNull { it.eatenAt }
            ?.let { Duration.between(it.eatenAt, clock.instant()).toMinutes() }
        return org.universalcgm.core.model.BasalRateTest.checkPreconditions(
            glucoseMgDl = glucose,
            trendMgDlPerMin = trend(),
            lastBolusMinutesAgo = bolusAgo,
            lastMealMinutesAgo = mealAgo,
            english = english,
        )
    }

    /** Starts the test (returns false if preconditions fail). */
    fun start(): Boolean {
        if (preconditions().isNotEmpty()) return false
        startAt = clock.instant()
        return true
    }

    /** Stops the test and analyzes the CGM series. */
    fun stop(): org.universalcgm.core.model.BasalRateTest.Result? {
        val start = startAt ?: return null
        startAt = null
        return org.universalcgm.core.model.BasalRateTest.analyze(cgm(), start, clock.instant())
    }

    fun cancel() {
        startAt = null
    }
}

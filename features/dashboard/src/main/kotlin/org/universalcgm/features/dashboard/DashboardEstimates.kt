package org.universalcgm.features.dashboard

import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.snapshotBlocking
import org.universalcgm.core.model.CoefficientEstimates
import java.time.Clock

/**
 * One-shot estimates for the meal dialog (owner request 2026-11-27): the carb ratio from
 * the correction-test median when the data has one, else 1800/TDD, then the meal-analysis
 * ratio through it. Reads each repository once with a 500 ms budget, like HealthViewModel —
 * never blocks the UI longer on a cold database.
 */
internal class DashboardEstimates(
    private val repository: MeasurementRepository,
    private val insulinDoses: InsulinDoseRepository?,
    private val carbMeals: CarbMealRepository?,
    private val clock: Clock,
) {
    /** Carb ratio (g per unit) or null when the recorded data cannot support one. */
    fun carbRatio(): Double? = CoefficientEstimates.carbRatio(
        doses = insulinDoses?.observeAll()?.snapshotBlocking(TIMEOUT_MS) ?: emptyList(),
        meals = carbMeals?.observeAll()?.snapshotBlocking(TIMEOUT_MS) ?: emptyList(),
        cgm = repository.observeAll().snapshotBlocking(TIMEOUT_MS),
        now = clock.instant(),
    )

    private companion object {
        const val TIMEOUT_MS = 500L
    }
}

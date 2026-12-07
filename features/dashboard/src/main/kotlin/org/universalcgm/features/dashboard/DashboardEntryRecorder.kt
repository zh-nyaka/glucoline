package org.universalcgm.features.dashboard

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.InsulinSelectionStore
import org.universalcgm.core.database.WorkoutRepository
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Records the dashboard's user entries — insulin injections, carb meals, and workouts —
 * into their repositories, with the default-insulin and merged-charts settings
 * riding along. Pure command side ([SRP]): the ViewModel only wires the repos and the
 * [scope]; nothing here reads state back.
 */
internal class DashboardEntryRecorder(
    private val scope: CoroutineScope,
    private val clock: Clock,
    private val insulinDoses: InsulinDoseRepository?,
    private val carbMeals: CarbMealRepository?,
    private val workouts: WorkoutRepository?,
    private val insulinSelection: InsulinSelectionStore?,
) {
    /** Default profile for a bolus/basal button: the matching Настройки choice (owner 2026-11-26). */
    fun insulinDefaultFor(bolus: Boolean): String? =
        if (bolus) {
            insulinSelection?.bolusId()
        } else {
            insulinSelection?.basalId()
        }

    /** Records an injection; [injectedAt] defaults to now when null (owner request 2026-11-26). */
    fun addInsulinDose(profileId: String, units: Double, injectedAt: Instant? = null) {
        val repo = insulinDoses ?: return
        scope.launch {
            repo.save(
                org.universalcgm.core.model.InsulinDose(
                    id = UUID.randomUUID(),
                    injectedAt = injectedAt ?: clock.instant(),
                    profileId = profileId,
                    units = units,
                ),
            )
            insulinSelection?.setLastUsedId(profileId)
        }
    }

    fun deleteInsulinDose(id: UUID) {
        val repo = insulinDoses ?: return
        scope.launch { repo.delete(id) }
    }

    /** Records a workout for the chart band + advice engine (TD1 system 05); [at] defaults to now (owner 2026-12-07). */
    fun recordWorkout(type: org.universalcgm.core.model.WorkoutType, durationMinutes: Int = 60, at: Instant? = null) {
        val repo = workouts ?: return
        scope.launch {
            repo.save(
                org.universalcgm.core.model.Workout(
                    type = type,
                    at = at ?: clock.instant(),
                    durationMinutes = durationMinutes,
                ),
            )
        }
    }

    /** Records a meal; [eatenAt] defaults to now when null. */
    fun addCarbMeal(
        carbsGrams: Double,
        kind: org.universalcgm.core.model.CarbKind,
        foodName: String?,
        eatenAt: Instant? = null,
        protein: Double = 0.0,
        fat: Double = 0.0,
    ) {
        val repo = carbMeals ?: return
        scope.launch {
            repo.save(
                org.universalcgm.core.model.CarbMeal(
                    id = UUID.randomUUID(),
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

    fun deleteCarbMeal(id: UUID) {
        val repo = carbMeals ?: return
        scope.launch { repo.delete(id) }
    }
}

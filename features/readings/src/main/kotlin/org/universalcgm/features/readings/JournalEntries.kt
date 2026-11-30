package org.universalcgm.features.readings

import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.Workout
import java.time.Instant

/** The «Журнал» filter chips (owner request 2026-11-30: one feed instead of four tabs). */
enum class JournalFilter { ALL, GLUCOSE, INSULIN, MEALS, WORKOUTS }

/** One row of the feed; [at] orders it, [key] is the stable list key. */
sealed class JournalEntry {
    abstract val at: Instant
    abstract val key: String

    data class Glucose(val measurement: Measurement) : JournalEntry() {
        override val at: Instant get() = measurement.measuredAt
        override val key: String get() = "g${measurement.id}"
    }

    data class Insulin(val dose: InsulinDose) : JournalEntry() {
        override val at: Instant get() = dose.injectedAt
        override val key: String get() = "i${dose.id}"
    }

    data class Meal(val meal: CarbMeal) : JournalEntry() {
        override val at: Instant get() = meal.eatenAt
        override val key: String get() = "m${meal.id}"
    }

    data class Training(val workout: Workout) : JournalEntry() {
        override val at: Instant get() = workout.at
        override val key: String get() = "w${workout.id}"
    }
}

object Journal {
    /**
     * The feed for [filter], newest first. «Все» leaves CGM out — a sensor writes a value
     * every few minutes and would bury the injections and meals; CGM lives under «Глюкоза»
     * (which also honours the search query).
     */
    fun entries(state: ReadingsUiState, filter: JournalFilter): List<JournalEntry> {
        val list: List<JournalEntry> = when (filter) {
            JournalFilter.ALL ->
                state.manual.map { JournalEntry.Glucose(it) } +
                    state.doses.map { JournalEntry.Insulin(it) } +
                    state.meals.map { JournalEntry.Meal(it) } +
                    state.workouts.map { JournalEntry.Training(it) }
            JournalFilter.GLUCOSE -> state.items.map { JournalEntry.Glucose(it) }
            JournalFilter.INSULIN -> state.doses.map { JournalEntry.Insulin(it) }
            JournalFilter.MEALS -> state.meals.map { JournalEntry.Meal(it) }
            JournalFilter.WORKOUTS -> state.workouts.map { JournalEntry.Training(it) }
        }
        return list.sortedByDescending { it.at }
    }
}

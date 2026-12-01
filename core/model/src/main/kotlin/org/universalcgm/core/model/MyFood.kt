package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID

/**
 * A habitual dish (owner request 2026-11-30: «у людей обычно есть привычная еда … мы ж
 * обычно плюс-минус одинаковую порцию едим и одинаково готовим»): one usual portion with
 * its label composition. Meals recorded under the same [name] are its measurements —
 * [FoodResponseAnalyzer] learns from them how this dish really moves glucose.
 */
data class MyFood(
    val id: UUID = UUID.randomUUID(),
    val name: String,
    /** Carbs in the usual portion, g. */
    val carbsGrams: Double,
    val proteinGrams: Double = 0.0,
    val fatGrams: Double = 0.0,
    /** The speed class used until the dish has its own measured curve. */
    val kind: CarbKind = CarbKind.MEDIUM,
    val createdAt: Instant = Instant.EPOCH,
) {
    init {
        require(name.isNotBlank()) { "name must not be blank" }
        require(carbsGrams > 0 && carbsGrams.isFinite()) { "carbs must be positive" }
    }

    /** A meal of this dish belongs to it by name (case-insensitive, trimmed). */
    fun matches(meal: CarbMeal): Boolean = meal.foodName?.trim()?.equals(name.trim(), ignoreCase = true) == true

    /** The meal to record when this dish is eaten: [carbs] g (the portion by default). */
    fun toMeal(at: Instant, carbs: Double = carbsGrams): CarbMeal {
        val scale = carbs / carbsGrams
        return CarbMeal(
            id = UUID.randomUUID(),
            eatenAt = at,
            carbsGrams = carbs,
            kind = kind,
            foodName = name.trim(),
            proteinGrams = proteinGrams * scale,
            fatGrams = fatGrams * scale,
        )
    }
}

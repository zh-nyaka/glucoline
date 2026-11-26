package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID
import kotlin.math.exp

/**
 * Carbohydrate action curves (owner request 2026-11-26): carbs raise glucose; the speed
 * class (fast/medium/slow — GI-based) sets the absorption curve's peak and duration.
 *
 * The curve shape reuses the dm61 exponential activity model (see [InsulinAction]):
 * a gamma-like "carbs absorbed per hour" curve that starts at 0, peaks at
 * [CarbKind.peakMinutes], and ends at [CarbKind.durationMinutes].
 *
 * Class parameters follow community carb models (eGI/eCarbs in Loop/AndroidAPS) and GI
 * categories: high GI (juice, sugar, white bread) — fast; medium (potato, rice, most
 * breads) — medium; low (pasta, buckwheat, dairy, legumes) — slow. Approximations for
 * visualization, not dosing advice.
 */
enum class CarbKind(
    val id: String,
    /** Display name in ru. */
    val label: String,
    val peakMinutes: Int,
    val durationMinutes: Int,
) {
    FAST("fast", "быстрые", peakMinutes = 30, durationMinutes = 120),
    MEDIUM("medium", "средние", peakMinutes = 60, durationMinutes = 210),
    SLOW("slow", "медленные", peakMinutes = 120, durationMinutes = 300),
}

/** One recorded meal: grams of carbs + the speed class. */
data class CarbMeal(
    val id: UUID,
    val eatenAt: Instant,
    val carbsGrams: Double,
    val kind: CarbKind,
    val foodName: String? = null,
) {
    init {
        require(carbsGrams > 0 && carbsGrams.isFinite()) { "carbs must be positive" }
    }
}

/**
 * Common foods with their typical absorption speed (GI categories; a helper for the
 * picker, the user can always choose a class manually).
 */
object FoodCatalog {
    data class Food(val name: String, val kind: CarbKind)

    val all: List<Food> = listOf(
        Food("Сок, сахар, мёд, конфеты", CarbKind.FAST),
        Food("Белый хлеб, булка, батон", CarbKind.FAST),
        Food("Банан, арбуз, дыня, виноград", CarbKind.FAST),
        Food("Картофель (пюре, печёный)", CarbKind.FAST),
        Food("Каша овсяная быстрого приготовления", CarbKind.MEDIUM),
        Food("Рис белый", CarbKind.MEDIUM),
        Food("Гречка", CarbKind.MEDIUM),
        Food("Хлеб ржаной, цельнозерновой", CarbKind.MEDIUM),
        Food("Макароны из твёрдых сортов", CarbKind.SLOW),
        Food("Яблоко, груша, цитрусовые", CarbKind.MEDIUM),
        Food("Молоко, кефир, йогурт без сахара", CarbKind.SLOW),
        Food("Бобовые (фасоль, чечевица, горох)", CarbKind.SLOW),
        Food("Пицца, фастфуд", CarbKind.MEDIUM),
    )

    fun kindFor(name: String): CarbKind? =
        all.firstOrNull { it.name.equals(name, ignoreCase = true) }?.kind
}

/**
 * Carb absorption activity in grams per hour, on the same dm61 curve family as insulin
 * (see [InsulinAction] for the formulas and provenance).
 */
object CarbAction {

    /** Grams of carbs absorbed per hour at [minutesSinceMeal] for a meal of [carbsGrams]. */
    fun absorptionPerHour(kind: CarbKind, minutesSinceMeal: Double, carbsGrams: Double): Double {
        val profile = InsulinProfile(
            id = "carb-${kind.id}",
            name = kind.label,
            kind = InsulinKind.RAPID,
            peakMinutes = kind.peakMinutes,
            durationMinutes = kind.durationMinutes,
            delayMinutes = 0,
        )
        return InsulinAction.activityPerHour(profile, minutesSinceMeal) * carbsGrams
    }

    /** Fraction of the meal still unabsorbed (0..1) — carbs on board. */
    fun remaining(kind: CarbKind, minutesSinceMeal: Double): Double {
        val profile = InsulinProfile(
            id = "carb-${kind.id}",
            name = kind.label,
            kind = InsulinKind.RAPID,
            peakMinutes = kind.peakMinutes,
            durationMinutes = kind.durationMinutes,
            delayMinutes = 0,
        )
        return InsulinAction.iobRemaining(profile, minutesSinceMeal)
    }
}

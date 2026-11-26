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
    /** Display name in en (owner request 2026-11-26). */
    val labelEn: String = label,
    val peakMinutes: Int,
    val durationMinutes: Int,
) {
    FAST("fast", "быстрые", "fast", peakMinutes = 30, durationMinutes = 120),
    MEDIUM("medium", "средние", "medium", peakMinutes = 60, durationMinutes = 210),
    SLOW("slow", "медленные", "slow", peakMinutes = 120, durationMinutes = 300),
}

/** Display label in the given language. */
fun CarbKind.displayLabel(english: Boolean): String = if (english) labelEn else label

/** One recorded meal: grams of carbs + the speed class + optional protein/fat (TD1 system 03). */
data class CarbMeal(
    val id: UUID,
    val eatenAt: Instant,
    val carbsGrams: Double,
    val kind: CarbKind,
    val foodName: String? = null,
    /** Protein grams (TD1 FPU: protein×4 + fat×9 → hidden carbs). */
    val proteinGrams: Double = 0.0,
    /** Fat grams. */
    val fatGrams: Double = 0.0,
) {
    init {
        require(carbsGrams > 0 && carbsGrams.isFinite()) { "carbs must be positive" }
        require(proteinGrams >= 0 && fatGrams >= 0) { "protein/fat must not be negative" }
    }

    /**
     * TD1 system 03: FPU = (protein×4 + fat×9) ÷ 100; hidden carbs = FPU × 8–10 g,
     * appearing 2–5 h after the meal (slow protein/fat conversion). Uses × 9 (the
     * conservative end, matching the source card).
     */
    fun hiddenCarbsGrams(): Double {
        val fpu = (proteinGrams * 4 + fatGrams * 9) / 100.0
        return fpu * 9.0
    }

    /** Total effective carbs: the labelled carbs + the hidden ones from protein/fat. */
    fun totalEffectiveCarbsGrams(): Double = carbsGrams + hiddenCarbsGrams()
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

/** Workout type for the advice engine (TD1 system 05). */
enum class WorkoutType(val label: String, val labelEn: String = label) {
    CARDIO("кардио", "cardio"),
    LIFTING("силовая", "lifting"),
}

fun WorkoutType.displayLabel(english: Boolean): String = if (english) labelEn else label

/** The last recorded workout (kept in prefs, not a full history). */
data class Workout(
    val type: WorkoutType,
    val at: Instant,
)

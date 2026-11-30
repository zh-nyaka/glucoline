package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID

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
 * Common foods with their per-100-g composition (owner request 2026-11-27): carbs
 * drive the meal dose; protein and fat add a DELAYED dose (see [FatProteinInsulin]).
 * A helper for the picker — the user can always choose a speed class manually.
 */
object FatProteinInsulin {
    data class Dosing(
        val proteinGrams: Double,
        val fatGrams: Double,
        /** (protein×4 + fat×9) ÷ 100. */
        val fpu: Double,
        /** Поздние «скрытые» углеводы, г (FPU × 9). */
        val hiddenCarbsGrams: Double,
        /** ЕД инсулина на них (через УК; без УК — 1 ЕД на FPU по Панковской). */
        val units: Double,
        /** Через сколько часов после еды подколоть (ручка). */
        val afterHours: Int,
        /** На сколько часов растянуть продлённый болюс (помпа). */
        val durationHours: Double,
    )

    /** Ниже 1 FPU (100 ккал из белков и жиров) эффект незначим → null. */
    fun compute(proteinGrams: Double, fatGrams: Double, carbRatioGPerUnit: Double? = null): Dosing? {
        val fpu = (proteinGrams * 4 + fatGrams * 9) / 100.0
        if (fpu < 1.0) return null
        val hidden = fpu * 9.0
        val units = if (carbRatioGPerUnit != null && carbRatioGPerUnit > 0) {
            hidden / carbRatioGPerUnit
        } else {
            fpu
        }
        // The article's own example: 302 kcal = "3 FPU over 5 h" — the ladder uses the
        // whole FPU count (floor), 8 h starting from the 4th.
        val whole = kotlin.math.floor(fpu).toInt()
        return Dosing(
            proteinGrams = proteinGrams,
            fatGrams = fatGrams,
            fpu = fpu,
            hiddenCarbsGrams = hidden,
            units = units,
            afterHours = if (whole >= 3) 3 else 2,
            durationHours = when {
                whole >= 4 -> 8.0
                whole == 3 -> 5.0
                whole == 2 -> 4.0
                else -> 3.0
            },
        )
    }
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

/**
 * One recorded workout: type + start + duration. Duration was added with the chart
 * marks (owner request 2026-11-28): the workout is drawn as a band over its span, so
 * its характер (type → band color) and длительность (band width) are both visible.
 */
data class Workout(
    val type: WorkoutType,
    val at: Instant,
    /** Planned/actual duration in minutes; drawn as the band width on the chart. */
    val durationMinutes: Int = 60,
    val id: java.util.UUID = java.util.UUID.randomUUID(),
)

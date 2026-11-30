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
 * Common foods with their per-100-g composition (owner request 2026-11-27): carbs
 * drive the meal dose; protein and fat add a DELAYED dose (see [FatProteinInsulin]).
 * A helper for the picker — the user can always choose a speed class manually.
 */
object FoodCatalog {
    data class Food(
        val name: String,
        /** Display name in en (owner request 2026-11-27). */
        val nameEn: String = name,
        val kind: CarbKind,
        /** Углеводы на 100 г продукта, г. */
        val carbsPer100g: Double = 0.0,
        /** Белки на 100 г, г. */
        val proteinPer100g: Double = 0.0,
        /** Жиры на 100 г, г. */
        val fatPer100g: Double = 0.0,
    )

    /** Популярные продукты, отсортированные по частоте в рационе РФ (owner 2026-11-27). */
    val all: List<Food> = listOf(
        // --- Хлеб и выпечка (ежедневно)
        Food("Хлеб белый", "White bread", CarbKind.FAST, 49.0, 8.0, 1.0),
        Food("Хлеб ржаной, цельнозерновой", "Rye/wholegrain bread", CarbKind.MEDIUM, 44.0, 7.0, 1.2),
        Food("Батон, булка", "Baguette, bun", CarbKind.FAST, 52.0, 8.0, 2.0),
        Food("Лаваш", "Lavash", CarbKind.FAST, 55.0, 9.0, 1.0),
        Food("Хлебцы", "Bread crisps", CarbKind.FAST, 70.0, 10.0, 2.0),
        Food("Сушки, сухари", "Rusks", CarbKind.FAST, 70.0, 10.0, 2.0),
        // --- Гарниры и каши
        Food("Картофель печёный, пюре", "Baked/mashed potato", CarbKind.FAST, 17.0, 2.0, 0.5),
        Food("Картофель отварной", "Boiled potato", CarbKind.MEDIUM, 16.0, 2.0, 0.1),
        Food("Картофель фри", "French fries", CarbKind.FAST, 30.0, 3.0, 15.0),
        Food("Макароны отварные", "Cooked pasta", CarbKind.SLOW, 25.0, 3.0, 1.0),
        Food("Гречка отварная", "Cooked buckwheat", CarbKind.MEDIUM, 20.0, 3.5, 1.0),
        Food("Рис отварной", "Cooked rice", CarbKind.MEDIUM, 25.0, 2.5, 0.5),
        Food("Каша овсяная", "Oatmeal", CarbKind.MEDIUM, 12.0, 2.5, 1.5),
        Food("Каша манная", "Semolina porridge", CarbKind.MEDIUM, 16.0, 2.8, 0.2),
        Food("Каша пшённая", "Millet porridge", CarbKind.MEDIUM, 15.0, 3.0, 1.0),
        Food("Перловка отварная", "Cooked pearl barley", CarbKind.SLOW, 20.0, 3.0, 1.0),
        // --- Молочное (ежедневно)
        Food("Молоко", "Milk", CarbKind.SLOW, 4.7, 3.0, 3.5),
        Food("Кефир", "Kefir", CarbKind.SLOW, 4.0, 3.0, 1.0),
        Food("Ряженка", "Ryazhenka", CarbKind.SLOW, 4.0, 3.0, 4.0),
        Food("Творог 5%", "Cottage cheese 5%", CarbKind.SLOW, 3.0, 17.0, 5.0),
        Food("Сметана 20%", "Sour cream 20%", CarbKind.SLOW, 3.0, 2.5, 20.0),
        Food("Йогурт сладкий", "Sweet yogurt", CarbKind.FAST, 12.0, 3.0, 2.5),
        Food("Сырники", "Cottage cheese pancakes", CarbKind.MEDIUM, 20.0, 14.0, 8.0),
        // --- Фрукты
        Food("Яблоко", "Apple", CarbKind.SLOW, 10.5, 0.4, 0.4),
        Food("Банан", "Banana", CarbKind.FAST, 21.0, 1.1, 0.3),
        Food("Мандарины, апельсины", "Mandarins, oranges", CarbKind.SLOW, 9.0, 0.8, 0.3),
        Food("Груша", "Pear", CarbKind.SLOW, 10.0, 0.4, 0.4),
        Food("Виноград", "Grapes", CarbKind.FAST, 16.0, 0.6, 0.2),
        Food("Арбуз", "Watermelon", CarbKind.FAST, 7.5, 0.6, 0.2),
        Food("Дыня", "Melon", CarbKind.FAST, 8.0, 0.6, 0.3),
        Food("Хурма", "Persimmon", CarbKind.FAST, 17.0, 0.5, 0.3),
        Food("Ягоды", "Berries", CarbKind.SLOW, 7.0, 0.7, 0.3),
        Food("Сухофрукты (изюм, курага)", "Dried fruits", CarbKind.FAST, 65.0, 2.0, 1.0),
        Food("Финики", "Dates", CarbKind.FAST, 70.0, 2.0, 0.5),
        // --- Сладкое
        Food("Сахар", "Sugar", CarbKind.FAST, 99.0, 0.0, 0.0),
        Food("Мёд", "Honey", CarbKind.FAST, 82.0, 0.3, 0.0),
        Food("Джем, варенье", "Jam", CarbKind.FAST, 65.0, 0.3, 0.0),
        Food("Сгущёнка", "Condensed milk", CarbKind.FAST, 56.0, 7.0, 8.0),
        Food("Печенье", "Cookies", CarbKind.FAST, 70.0, 6.0, 15.0),
        Food("Пряники, вафли", "Gingerbread, wafers", CarbKind.FAST, 75.0, 5.0, 8.0),
        Food("Конфеты", "Candy", CarbKind.FAST, 60.0, 2.0, 10.0),
        Food("Зефир, пастила", "Marshmallow, pastila", CarbKind.FAST, 78.0, 0.8, 0.1),
        Food("Шоколад молочный", "Milk chocolate", CarbKind.FAST, 55.0, 5.0, 30.0),
        Food("Шоколад тёмный 70%", "Dark chocolate 70%", CarbKind.FAST, 37.0, 9.0, 42.0),
        Food("Торт, пирожное", "Cake, pastry", CarbKind.FAST, 60.0, 5.0, 20.0),
        Food("Мороженое", "Ice cream", CarbKind.FAST, 25.0, 3.5, 11.0),
        Food("Халва", "Halva", CarbKind.FAST, 55.0, 12.0, 30.0),
        Food("Кукурузные хлопья", "Corn flakes", CarbKind.FAST, 84.0, 7.0, 0.5),
        // --- Готовые блюда
        Food("Пельмени, вареники", "Pelmeni, vareniki", CarbKind.MEDIUM, 20.0, 8.0, 6.0),
        Food("Плов", "Pilaf", CarbKind.MEDIUM, 25.0, 6.0, 6.0),
        Food("Пицца", "Pizza", CarbKind.MEDIUM, 26.0, 11.0, 10.0),
        Food("Бургер", "Burger", CarbKind.MEDIUM, 25.0, 13.0, 12.0),
        Food("Шаурма", "Shawarma", CarbKind.MEDIUM, 22.0, 12.0, 10.0),
        Food("Суши, роллы", "Sushi rolls", CarbKind.MEDIUM, 25.0, 6.0, 3.0),
        Food("Блины, оладьи", "Pancakes, fritters", CarbKind.FAST, 30.0, 6.0, 4.0),
        Food("Пирожки", "Pies", CarbKind.FAST, 35.0, 7.0, 10.0),
        Food("Котлета жареная", "Fried cutlet", CarbKind.FAST, 12.0, 13.0, 15.0),
        Food("Суп с картофелем (борщ, щи)", "Potato soup (borscht)", CarbKind.MEDIUM, 6.0, 1.5, 1.5),
        // --- Овощи и бобовые
        Food("Свёкла отварная", "Boiled beetroot", CarbKind.MEDIUM, 10.0, 1.7, 0.2),
        Food("Морковь", "Carrot", CarbKind.MEDIUM, 7.0, 1.3, 0.1),
        Food("Тыква печёная", "Baked pumpkin", CarbKind.MEDIUM, 8.0, 1.0, 0.1),
        Food("Горошек зелёный", "Green peas", CarbKind.SLOW, 7.0, 5.0, 0.4),
        Food("Кукуруза", "Sweet corn", CarbKind.MEDIUM, 19.0, 3.0, 1.0),
        Food("Фасоль отварная", "Cooked beans", CarbKind.SLOW, 8.0, 7.0, 0.5),
        Food("Чечевица отварная", "Cooked lentils", CarbKind.SLOW, 9.0, 8.0, 0.5),
        // --- Напитки
        Food("Чай, кофе с сахаром", "Tea/coffee with sugar", CarbKind.FAST, 6.0, 0.2, 0.5),
        Food("Компот", "Compote", CarbKind.FAST, 12.0, 0.2, 0.0),
        Food("Кола, лимонад", "Cola, soda", CarbKind.FAST, 11.0, 0.0, 0.0),
        Food("Сок апельсиновый", "Orange juice", CarbKind.FAST, 10.0, 0.7, 0.2),
        Food("Квас", "Kvass", CarbKind.FAST, 5.0, 0.2, 0.0),
        // --- Снеки
        Food("Чипсы", "Chips", CarbKind.FAST, 50.0, 5.0, 30.0),
        Food("Орехи", "Nuts", CarbKind.SLOW, 10.0, 15.0, 65.0),
        Food("Арахис", "Peanuts", CarbKind.SLOW, 10.0, 26.0, 45.0),
        Food("Семечки", "Sunflower seeds", CarbKind.SLOW, 10.0, 20.0, 50.0),
    )

    fun byName(name: String): Food? =
        all.firstOrNull { it.name.equals(name, ignoreCase = true) || it.nameEn.equals(name, ignoreCase = true) }

    fun kindFor(name: String): CarbKind? = byName(name)?.kind

    /** The "БЖ" marker: the food's protein+fat per 100 г reach one FPU. */
    fun isFatProteinFood(food: Food): Boolean {
        val fpu = (food.proteinPer100g * 4 + food.fatPer100g * 9) / 100.0
        return fpu >= 1.0
    }
}

/**
 * Insulin for protein & fat — the FPU method (owner request 2026-11-27).
 *
 * Source: Evert AB, "Factors Beyond Carbohydrate to Consider When Determining
 * Mealtime Insulin Doses", Diabetes Spectr 2020;33:149–155 (PMC7228813), Table 1 —
 * the Pankowska equation:
 *  - FPU = (protein×4 + fat×9) ÷ 100  (1 FPU = 100 kcal from protein & fat);
 *  - 1 unit of insulin per FPU, given as an extended/dual bolus;
 *  - duration: 3 h at 1 FPU, 4 h at 2, 5 h at 3, 8 h beyond 3 FPUs;
 *  - MDI: the additional dose 60–90+ min after the meal (later is safer — Campbell:
 *    3 h post-meal caused no hypoglycemia vs 60% at meal start).
 *
 * Personalization: with the user's carb ratio the dose is scaled through the late
 * "hidden carbs" (FPU × 9 g, the same model [CarbMeal.hiddenCarbsGrams] uses);
 * without a ratio it falls back to the canonical 1 U per FPU. Below 1 FPU the
 * effect is negligible (Paterson: ≥12.5 g protein in a mixed meal).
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

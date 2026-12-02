package org.universalcgm.core.model

import kotlin.math.ceil

/**
 * Alcoholic drinks catalog + a drink-specific glucose model (owner request 2026-11-27).
 *
 * Two independent effects, from the owner's memo (tcoyd.org) and standard physiology:
 *  - NOW: the drink's carbs raise glucose — resolvable with insulin, like any meal;
 *  - LATER: ethanol suppresses liver gluconeogenesis → delayed hypo risk, lasting
 *    roughly alcoholGrams ÷ 8 g/h after drinking (0.789 g/ml ethanol density).
 *
 * The per-drink recommendation is DERIVED from these two numbers (ABV + carbs per
 * 100 ml) and the portion volume — nothing is hardcoded per drink.
 */
data class AlcoholicDrink(
    val id: String,
    /** Название (ru). */
    val name: String,
    /** Название (en). */
    val nameEn: String = name,
    /** Градусы, % об. */
    val abvPercent: Double,
    /** Углеводы, г на 100 мл. */
    val carbsPer100Ml: Double,
    /** Стандартная порция, мл. */
    val defaultVolumeMl: Int,
    /** Класс скорости углеводов (для записи приёма и кривой). */
    val kind: CarbKind = CarbKind.FAST,
)

/** Популярные напитки: вино, пиво, крепкие, сладкий крепкий алкоголь. */
object AlcoholCatalog {
    val all: List<AlcoholicDrink> = listOf(
        // Вино и игристое
        AlcoholicDrink("wine_dry", "Вино сухое", "Dry wine", 12.5, 0.3, 150),
        AlcoholicDrink("wine_semidry", "Вино полусухое", "Semi-dry wine", 12.0, 3.0, 150),
        AlcoholicDrink("wine_semisweet", "Вино полусладкое", "Semi-sweet wine", 12.0, 6.0, 150),
        AlcoholicDrink("wine_sweet", "Вино сладкое/десертное", "Sweet/dessert wine", 16.0, 13.0, 100),
        AlcoholicDrink("champagne_brut", "Шампанское брют", "Champagne brut", 12.0, 1.0, 150),
        AlcoholicDrink("champagne_semi", "Шампанское полусладкое", "Champagne semi-sweet", 12.0, 7.0, 150),
        // Пиво и сидр
        AlcoholicDrink("beer_light", "Пиво светлое", "Light beer", 4.5, 3.5, 500, CarbKind.MEDIUM),
        AlcoholicDrink("beer_dark", "Пиво тёмное", "Dark beer", 5.5, 6.5, 500, CarbKind.MEDIUM),
        AlcoholicDrink("beer_nonalc", "Пиво безалкогольное", "Non-alcoholic beer", 0.5, 5.0, 500, CarbKind.MEDIUM),
        AlcoholicDrink("cider", "Сидр", "Cider", 5.0, 5.0, 330),
        // Крепкие — углеводов нет
        AlcoholicDrink("vodka", "Водка", "Vodka", 40.0, 0.0, 50),
        AlcoholicDrink("whisky", "Виски", "Whisky", 40.0, 0.0, 50),
        AlcoholicDrink("cognac", "Коньяк", "Cognac", 40.0, 0.5, 50),
        AlcoholicDrink("gin", "Джин", "Gin", 43.0, 0.0, 50),
        AlcoholicDrink("rum", "Ром", "Rum", 40.0, 0.0, 50),
        AlcoholicDrink("tequila", "Текила", "Tequila", 38.0, 0.0, 50),
        // Сладкий крепкий
        AlcoholicDrink("vermouth", "Вермут/мартини", "Vermouth/martini", 16.0, 14.0, 100),
        AlcoholicDrink("porto", "Портвейн", "Port wine", 20.0, 12.0, 100),
        AlcoholicDrink("liqueur", "Ликёр", "Liqueur", 25.0, 35.0, 50),
    )

    fun byId(id: String): AlcoholicDrink? = all.firstOrNull { it.id == id }
}

/**
 * Пер-порционная оценка и рекомендация: градус + углеводы + объём → эффект сейчас,
 * риск позже и что делать. Bilingual, like [GlucoseAdvice].
 */
object AlcoholAdvice {
    /** Немедленный эффект углеводов порции. */
    enum class Rise { NONE, SMALL, MODERATE, LARGE }

    /** Отложенный риск гипо от алкоголя. */
    enum class HypoRisk { NONE, LOW, MODERATE, HIGH }

    data class Assessment(
        val drink: AlcoholicDrink,
        val volumeMl: Double,
        /** Углеводы порции, г. */
        val carbsGrams: Double,
        /** Чистый алкоголь порции, г (0.789 г/мл). */
        val alcoholGrams: Double,
        /** Стандартные дозы (1 доза = 10 г алкоголя, ВОЗ). */
        val standardDrinks: Double,
        val rise: Rise,
        val hypoRisk: HypoRisk,
        /** Сколько часов подавлен глюконеогенез (~8 г/ч метаболизма). */
        val suppressionHours: Int,
        /** ЕД инсулина на углеводы порции (null без УК или без углеводов). */
        val insulinUnits: Double?,
    )

        fun assess(
        drink: AlcoholicDrink,
        volumeMl: Double,
        carbRatioGPerUnit: Double? = null,
    ): Assessment {
        val carbs = drink.carbsPer100Ml * volumeMl / 100.0
        val alcohol = volumeMl * drink.abvPercent / 100.0 * 0.789
        val rise = when {
            carbs < 2.0 -> Rise.NONE
            carbs < 10.0 -> Rise.SMALL
            carbs < 25.0 -> Rise.MODERATE
            else -> Rise.LARGE
        }
        val risk = when {
            alcohol < 10.0 -> HypoRisk.NONE
            alcohol < 20.0 -> HypoRisk.LOW
            alcohol < 40.0 -> HypoRisk.MODERATE
            else -> HypoRisk.HIGH
        }
        return Assessment(
            drink = drink,
            volumeMl = volumeMl,
            carbsGrams = carbs,
            alcoholGrams = alcohol,
            standardDrinks = alcohol / 10.0,
            rise = rise,
            hypoRisk = risk,
            suppressionHours = ceil(alcohol / 8.0).toInt(),
            insulinUnits = if (carbRatioGPerUnit != null && carbRatioGPerUnit > 0 && carbs > 0) {
                carbs / carbRatioGPerUnit
            } else null,
        )
    }

    /**
     * Рекомендация к конкретной порции: 3–4 строки — эффект сейчас, риск позже,
     * главное правило сочетания и действия перед сном.
     */
    fun recommendation(a: Assessment, english: Boolean): List<String> {
        val ru = !english
        val lines = mutableListOf<String>()
        val carbs = "%.0f".format(a.carbsGrams)
        val alcohol = "%.0f".format(a.alcoholGrams)

        // 1) Сейчас — углеводный эффект порции.
        // Whole pen steps (owner 2026-12-02); less than a step is not a dose.
        val insulin = a.insulinUnits?.let { DoseStep.round(it) }?.takeIf { it > 0 }?.let {
            val u = formatAmount(it)
            if (ru) " ≈ $u ЕД" else " ≈ $u U"
        } ?: ""
        when (a.rise) {
            Rise.NONE -> lines.add(
                if (ru) "Сейчас: $carbs г углеводов — глюкозу не поднимет." else "Now: $carbs g carbs — it will not raise glucose.",
            )
            Rise.SMALL -> lines.add(
                if (ru) "Сейчас: $carbs г углеводов — лёгкий подъём$insulin." else "Now: $carbs g carbs — a slight rise$insulin.",
            )
            Rise.MODERATE -> lines.add(
                if (ru) "Сейчас: $carbs г углеводов — заметный подъём$insulin, как небольшая еда." else "Now: $carbs g carbs — a noticeable rise$insulin, like a small meal.",
            )
            Rise.LARGE -> lines.add(
                if (ru) "Сейчас: $carbs г углеводов — сильный подъём$insulin." else "Now: $carbs g carbs — a strong rise$insulin.",
            )
        }

        // 2) Позже — алкогольный эффект: тормозит глюконеогенез (выработка глюкозы печенью).
        val hours = a.suppressionHours
        when (a.hypoRisk) {
            HypoRisk.NONE -> lines.add(
                if (ru) "Позже: $alcohol г алкоголя — глюконеогенез почти не затронут." else "Later: $alcohol g alcohol — gluconeogenesis barely affected.",
            )
            HypoRisk.LOW -> lines.add(
                if (ru) "Позже: $alcohol г алкоголя тормозит глюконеогенез — мягкое снижение через пару часов." else "Later: $alcohol g alcohol slows gluconeogenesis — a mild drop in a couple of hours.",
            )
            HypoRisk.MODERATE -> lines.add(
                if (ru) "Позже: $alcohol г алкоголя тормозит глюконеогенез — риск позднего гипо до $hours ч." else "Later: $alcohol g alcohol slows gluconeogenesis — delayed hypo risk for up to $hours h.",
            )
            HypoRisk.HIGH -> lines.add(
                if (ru) "Позже: $alcohol г алкоголя сильно тормозит глюконеогенез — высокий риск ночного гипо до $hours ч." else "Later: $alcohol g alcohol strongly suppresses gluconeogenesis — high overnight hypo risk for up to $hours h.",
            )
        }

        // 3) Главное правило именно этого сочетания.
        val carbsLow = a.rise == Rise.NONE || a.rise == Rise.SMALL
        val riskHigh = a.hypoRisk == HypoRisk.MODERATE || a.hypoRisk == HypoRisk.HIGH
        when {
            carbsLow && riskHigh -> lines.add(
                if (ru) "Самое рискованное сочетание: сейчас не поднимет, потом снизит — поесть углеводы до и во время."
                else "The riskiest mix: no rise now, a drop later — eat carbs before and while drinking.",
            )
            !carbsLow && riskHigh -> lines.add(
                if (ru) "Поднимет сейчас и снизит позже — на корректирующий болюс брать меньше полной дозы: часть подъёма закроет позднее снижение алкоголя."
                else "Raises now and drops later — under-dose the correction: the alcohol drop will cover part of the rise.",
            )
            !carbsLow && !riskHigh -> lines.add(
                if (ru) "Подъём сейчас больше, чем снижение потом." else "The rise now outweighs the drop later.",
            )
            else -> lines.add(
                if (ru) "Оба эффекта слабые." else "Both effects are mild.",
            )
        }

        // 4) Перед сном (из памятки) — только при реальном риске.
        if (riskHigh) {
            lines.add(
                if (ru) "Перед сном: проверить глюкозу, убедиться что сигнал датчика слышно, быстрые углеводы у кровати; при необходимости — будильник на ночную проверку."
                else "Before bed: check glucose, make sure the sensor alarm is audible, keep fast carbs at the bedside; set an alarm for a night check if needed.",
            )
        }
        return lines
    }
}

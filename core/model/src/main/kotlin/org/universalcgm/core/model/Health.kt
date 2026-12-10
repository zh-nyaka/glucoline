package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID

/**
 * Health tracking for diabetes complications (owner request 2026-11-27): each
 * complication gets a 1–10 rating with a recommended check interval. HbA1c is a special
 * "lab" item at the top (3-month interval); everything else is a self-rated 1–10.
 *
 * The values are subjective self-assessments, NOT diagnoses — they show trends over
 * time so the user (and their doctor) can spot deterioration between formal check-ups.
 */
data class HealthMetric(
    val id: String,
    /** Display name, ru. */
    val name: String,
    /** Display name, en. */
    val nameEn: String,
    /** How often to check (months); 0 = no fixed schedule. */
    val checkIntervalMonths: Int,
    /** True for lab values (HbA1c, lipids…) that need a blood test. */
    val isLabValue: Boolean = false,

    /**
     * The measurement unit of the quantitative input (owner request 2026-12-10: «в здоровье
     * показатели нужно разрешить вводить количественно, а не только звёздочками»).
     * Set together with [isLabValue] for every metric that has real quantitative criteria;
     * also shown as the input field's hint. Null = no numeric input.
     */
    val unit: String? = null,
    val unitEn: String? = null,
    /** Category for grouping. */
    val category: HealthCategory,
)

enum class HealthCategory(val labelRu: String, val labelEn: String) {
    LAB("Лаборатория", "Lab"),
    EYES("Зрение", "Eyes"),
    KIDNEYS("Почки", "Kidneys"),
    NERVES("Нервная система", "Nerves"),
    FEET("Стопы", "Feet"),
    HEART("Сердце и сосуды", "Heart & vessels"),
    THYROID("Щитовидная железа", "Thyroid"),
    OTHER("Прочее", "Other"),
}

object HealthCatalog {
    val all: List<HealthMetric> = listOf(
        // Lab — top of the list
        HealthMetric("hba1c", "HbA1c", "HbA1c", 3, isLabValue = true, unit = "%", unitEn = "%", category = HealthCategory.LAB),
        HealthMetric("lipids", "Липиды (холестерин)", "Lipids (cholesterol)", 12, isLabValue = true, unit = "ммоль/л", unitEn = "mmol/L", category = HealthCategory.LAB),
        HealthMetric("creatinine", "Креатинин, eGFR", "Creatinine, eGFR", 12, isLabValue = true, unit = "мкмоль/л", unitEn = "µmol/L", category = HealthCategory.LAB),
        HealthMetric("urine_acr", "Альбумин в моче (ACR)", "Urine albumin (ACR)", 12, isLabValue = true, unit = "мг/ммоль", unitEn = "mg/mmol", category = HealthCategory.LAB),
        // Eyes (owner 2026-12-10: quantitative input — the optometrist's decimal acuity)
        HealthMetric("vision_left", "Зрение (левый глаз)", "Vision (left eye)", 12, isLabValue = true, unit = "острота", unitEn = "acuity", category = HealthCategory.EYES),
        HealthMetric("vision_right", "Зрение (правый глаз)", "Vision (right eye)", 12, isLabValue = true, unit = "острота", unitEn = "acuity", category = HealthCategory.EYES),
        HealthMetric("retinopathy", "Ретинопатия", "Retinopathy", 12, isLabValue = true, unit = "стадия (0–4)", unitEn = "stage (0–4)", category = HealthCategory.EYES),
        // Kidneys
        HealthMetric("kidney_function", "Функция почек (самочувствие)", "Kidney function (self)", 6, category = HealthCategory.KIDNEYS),
        // Nerves
        HealthMetric("neuropathy_hands", "Нейропатия (руки)", "Neuropathy (hands)", 12, category = HealthCategory.NERVES),
        HealthMetric("neuropathy_feet", "Нейропатия (стопы)", "Neuropathy (feet)", 12, category = HealthCategory.NERVES),
        // Feet
        HealthMetric("foot_skin", "Кожа стоп", "Foot skin", 3, category = HealthCategory.FEET),
        HealthMetric("foot_sensitivity", "Чувствительность стоп", "Foot sensitivity", 6, category = HealthCategory.FEET),
        // Heart (owner 2026-12-10: quantitative input — systolic, the thresholds exist)
        HealthMetric("blood_pressure", "Артериальное давление", "Blood pressure", 3, isLabValue = true, unit = "мм рт.ст. (сист.)", unitEn = "mm Hg (systolic)", category = HealthCategory.HEART),
        HealthMetric("heart_health", "Сердце (самочувствие)", "Heart (self)", 12, category = HealthCategory.HEART),
        // Thyroid (owner 2026-12-10: quantitative input — TSH)
        HealthMetric("thyroid", "Щитовидная железа (ТТГ)", "Thyroid (TSH)", 12, isLabValue = true, unit = "мЕд/л", unitEn = "mU/L", category = HealthCategory.THYROID),
        // Other
        HealthMetric("weight", "Вес", "Weight", 3, category = HealthCategory.OTHER),
        HealthMetric("energy", "Общее самочувствие", "Overall wellbeing", 3, category = HealthCategory.OTHER),
    )

    fun byId(id: String): HealthMetric? = all.firstOrNull { it.id == id }

    fun displayName(id: String, english: Boolean): String =
        byId(id)?.let { if (english) it.nameEn else it.name } ?: id
}

/** One rating entry: a 1–10 score plus an optional numeric value at a point in time. */
data class HealthEntry(
    val id: UUID,
    val metricId: String,
    val at: Instant,
    /** Self-rating 1–10 (10 = best). For lab metrics this is the doctor's/lab score. */
    val score: Int,
    /** The actual measured value (e.g. HbA1c = 6.3, vision = -1.25 diopters). */
    val numericValue: Double? = null,
    /** Unit label for the numeric value (e.g. "%", "ммоль/л", ""). */
    val unit: String? = null,
) {
    init {
        require(score in 1..10) { "score must be 1-10" }
    }
}

/**
 * The next-check countdown and the value dynamics for health metrics (owner request
 * 2026-11-30: «запоминать введённые данные, отслеживать динамику, и если пришло время
 * проверить — подписать а ля "проверить через 2 недели"»). Pure date/wording logic,
 * unit-tested; the UI only feeds the latest entries and prints what comes back.
 */
object HealthSchedule {

    /** Days until the next check (negative = overdue); null when there is no schedule. */
    fun daysUntilCheck(latestAt: Instant, intervalMonths: Int, now: Instant): Long? {
        if (intervalMonths <= 0) return null
        val dueAt = latestAt.atZone(java.time.ZoneOffset.UTC)
            .plusMonths(intervalMonths.toLong())
            .toInstant()
        return java.time.Duration.between(now, dueAt).toDays()
    }

    /**
     * «проверить через 2 недели» / «пора проверить (опоздание 3 недели)» — null when the
     * metric has no schedule ([HealthMetric.checkIntervalMonths] = 0).
     */
    fun nextCheckHint(latestAt: Instant, intervalMonths: Int, now: Instant, english: Boolean): String? {
        val days = daysUntilCheck(latestAt, intervalMonths, now) ?: return null
        return if (days > 0) {
            if (english) "recheck in ${humanSpan(days, english)}" else "проверить через ${humanSpan(days, english)}"
        } else {
            if (english) "check due (${humanSpan(-days, english)} late)" else "пора проверить (опоздание ${humanSpan(-days, english)})"
        }
    }

    /**
     * The dynamics between the two newest entries: «6,8 → 6,3 (−0,5)» for numeric values,
     * «7 → 8 (+1)» for ratings. Null when there is nothing to compare yet.
     */
    fun dynamicsHint(newest: HealthEntry?, previous: HealthEntry?, english: Boolean): String? {
        if (newest == null || previous == null) return null
        val n = newest.numericValue
        val p = previous.numericValue
        return if (n != null && p != null) {
            "${num(p, english)} → ${num(n, english)} ${deltaHint(newest, previous, english)}"
        } else {
            "${previous.score} → ${newest.score} ${deltaHint(newest, previous, english)}"
        }
    }

    /** Just the change part: «(−0,5)» / «(+1)» / «(±0)». */
    fun deltaHint(newest: HealthEntry, previous: HealthEntry, english: Boolean): String {
        val n = newest.numericValue
        val p = previous.numericValue
        return if (n != null && p != null) {
            signed(n - p, english)
        } else {
            signedScore(newest.score - previous.score)
        }
    }

    /** «6,3» / «6.3» — a lab-style value without the unit, locale-consistent. */
    fun formatValue(value: Double, english: Boolean): String = num(value, english)

    /** «3 дня», «2 недели», «месяц» — rounded to a human unit (30 дней = месяц). */
    fun humanSpan(days: Long, english: Boolean): String {
        val d = days.coerceAtLeast(0)
        return when {
            d <= 10 -> if (english) "$d ${enWord(d, "day", "days")}" else ruPlural(d, "день", "дня", "дней")
            d < 30 -> {
                val w = d / 7
                if (english) "$w ${enWord(w, "week", "weeks")}" else ruPlural(w, "неделя", "недели", "недель")
            }
            else -> {
                val m = (d / 30).coerceAtLeast(1)
                if (english) "$m ${enWord(m, "month", "months")}" else ruPlural(m, "месяц", "месяца", "месяцев")
            }
        }
    }

    private fun signed(delta: Double, english: Boolean): String = when {
        delta > 0 -> "(+${num(delta, english)})"
        delta < 0 -> "(−${num(-delta, english)})"
        else -> "(±0)"
    }

    private fun signedScore(delta: Int): String = when {
        delta > 0 -> "(+$delta)"
        delta < 0 -> "(−${-delta})"
        else -> "(±0)"
    }

    private fun num(value: Double, english: Boolean): String {
        val s = if (value == value.toInt().toDouble()) {
            value.toInt().toString()
        } else {
            String.format(java.util.Locale.ROOT, "%.1f", value)
        }
        return if (english) s else s.replace('.', ',')
    }

    private fun enWord(n: Long, one: String, many: String): String = if (n == 1L) one else many

    private fun ruPlural(n: Long, one: String, few: String, many: String): String {
        val mod10 = (n % 10).toInt()
        val mod100 = (n % 100).toInt()
        val word = when {
            mod10 == 1 && mod100 != 11 -> one
            mod10 in 2..4 && mod100 !in 12..14 -> few
            else -> many
        }
        return "$n $word"
    }
}

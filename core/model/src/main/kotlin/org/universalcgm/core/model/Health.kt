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
        HealthMetric("hba1c", "HbA1c", "HbA1c", 3, isLabValue = true, category = HealthCategory.LAB),
        HealthMetric("lipids", "Липиды (холестерин)", "Lipids (cholesterol)", 12, isLabValue = true, category = HealthCategory.LAB),
        HealthMetric("creatinine", "Креатинин, eGFR", "Creatinine, eGFR", 12, isLabValue = true, category = HealthCategory.LAB),
        HealthMetric("urine_acr", "Альбумин в моче (ACR)", "Urine albumin (ACR)", 12, isLabValue = true, category = HealthCategory.LAB),
        // Eyes
        HealthMetric("vision_left", "Зрение (левый глаз)", "Vision (left eye)", 12, category = HealthCategory.EYES),
        HealthMetric("vision_right", "Зрение (правый глаз)", "Vision (right eye)", 12, category = HealthCategory.EYES),
        HealthMetric("retinopathy", "Ретинопатия", "Retinopathy", 12, category = HealthCategory.EYES),
        // Kidneys
        HealthMetric("kidney_function", "Функция почек (самочувствие)", "Kidney function (self)", 6, category = HealthCategory.KIDNEYS),
        // Nerves
        HealthMetric("neuropathy_hands", "Нейропатия (руки)", "Neuropathy (hands)", 12, category = HealthCategory.NERVES),
        HealthMetric("neuropathy_feet", "Нейропатия (стопы)", "Neuropathy (feet)", 12, category = HealthCategory.NERVES),
        // Feet
        HealthMetric("foot_skin", "Кожа стоп", "Foot skin", 3, category = HealthCategory.FEET),
        HealthMetric("foot_sensitivity", "Чувствительность стоп", "Foot sensitivity", 6, category = HealthCategory.FEET),
        // Heart
        HealthMetric("blood_pressure", "Артериальное давление", "Blood pressure", 3, category = HealthCategory.HEART),
        HealthMetric("heart_health", "Сердце (самочувствие)", "Heart (self)", 12, category = HealthCategory.HEART),
        // Thyroid
        HealthMetric("thyroid", "Щитовидная железа", "Thyroid", 12, category = HealthCategory.THYROID),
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

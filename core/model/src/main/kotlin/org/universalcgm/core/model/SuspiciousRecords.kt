package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Records that look wrong (owner request 2026-12-01: «подозрительные данные красным
 * шрифтом выделять в журнале»). Each rule is one of the things found by hand in the
 * owner's export; none of them is certain, so they are hints to check, never auto-fixes:
 *
 * - [Kind.NO_EFFECT] — a bolus with no meal around that barely moved glucose (10 U at night
 *   with glucose holding at 10: a typo, or the shot didn't go in);
 * - [Kind.BOLUS_WITHOUT_MEAL] — a meal-sized bolus with no meal recorded and glucose not
 *   high enough to need it (7 U in the morning, breakfast not logged);
 * - [Kind.DROP_TOO_BIG] — a small correction followed by a drop several times its expected
 *   size (1 U, 13.2 → 5.1: the sensor read high, or something unlogged);
 * - [Kind.OTHER_INSULIN] — not the insulin chosen in Настройки (an Aspart among Fiasp:
 *   the old «aspart by default»);
 * - [Kind.IMPOSSIBLE_VALUE] — a glucose value outside [GlucoseBounds].
 *
 * Glucose is read meter-recalibrated ([MeterRecalibration]); a check needs its window over.
 */
object SuspiciousRecords {
    enum class Kind { NO_EFFECT, BOLUS_WITHOUT_MEAL, DROP_TOO_BIG, OTHER_INSULIN, IMPOSSIBLE_VALUE }

    data class Flag(val kind: Kind, val text: String)

    const val CHECK_H = 4L
    const val MIN_UNITS_NO_EFFECT = 2.0
    /** «No effect»: the drop is under this share of units × ISF. */
    const val NO_EFFECT_SHARE = 0.3
    const val MIN_UNITS_MEAL_SIZED = 3.0
    /** A bolus is «more than a correction» when it exceeds the correction need by this. */
    const val EXTRA_UNITS = 2.0
    const val DROP_TOO_BIG_FACTOR = 2.5
    const val DROP_TOO_BIG_MIN_MG_DL = 90.0

    fun find(
        measurements: List<Measurement>,
        meals: List<CarbMeal>,
        doses: List<InsulinDose>,
        isfMgDl: Double?,
        targetMgDl: Double,
        bolusInsulinId: String?,
        basalInsulinId: String?,
        now: Instant,
        english: Boolean,
    ): Map<UUID, List<Flag>> {
        val out = mutableMapOf<UUID, MutableList<Flag>>()
        fun flag(id: UUID, kind: Kind, ru: String, en: String) {
            out.getOrPut(id) { mutableListOf() } += Flag(kind, if (english) en else ru)
        }

        // INVALID rows are already shown as such; an impossible value marked otherwise is the suspect.
        measurements.filter { it.qualityStatus != QualityStatus.INVALID && !GlucoseBounds.contains(it.valueMgDl) }.forEach {
            flag(it.id, Kind.IMPOSSIBLE_VALUE, "невозможное значение глюкозы — в расчётах не учитывается", "impossible glucose value — left out of the analyses")
        }

        val cgm = MeterRecalibration.apply(measurements)
            .filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }.sortedBy { it.measuredAt }
        val boluses = doses.filter { InsulinCatalog.byId(it.profileId)?.kind?.bolus == true }

        for (d in doses) {
            val profile = InsulinCatalog.byId(d.profileId) ?: continue
            val chosen = if (profile.kind.bolus) bolusInsulinId else basalInsulinId
            if (chosen != null && chosen != d.profileId) {
                val name = InsulinCatalog.displayName(chosen, english)
                flag(d.id, Kind.OTHER_INSULIN, "не тот инсулин, что в Настройках ($name) — так и было?", "not the insulin chosen in Settings ($name) — was it?")
            }
        }

        for (d in boluses) {
            val end = d.injectedAt.plus(Duration.ofHours(CHECK_H))
            val g0 = CgmSampling.valueAt(cgm, d.injectedAt, 10, 20) ?: continue
            val mealNear = meals.any { it.eatenAt >= d.injectedAt.minus(Duration.ofMinutes(60)) && it.eatenAt <= d.injectedAt.plus(Duration.ofMinutes(120)) }
            val need = isfMgDl?.takeIf { it > 0 }?.let { ((g0 - targetMgDl) / it).coerceAtLeast(0.0) }

            if (!mealNear && d.units >= MIN_UNITS_MEAL_SIZED && need != null && d.units > need + EXTRA_UNITS) {
                flag(d.id, Kind.BOLUS_WITHOUT_MEAL, "болюс без записанной еды — еда не записана?", "a bolus with no meal recorded — a meal missing?")
            }

            if (now < end || isfMgDl == null || isfMgDl <= 0) continue
            // The effect is judged only when nothing else could have moved glucose.
            val quiet = meals.none { it.eatenAt >= d.injectedAt.minus(Duration.ofMinutes(60)) && it.eatenAt <= end } &&
                boluses.none { it.id != d.id && it.injectedAt > d.injectedAt.minus(Duration.ofHours(2)) && it.injectedAt <= end }
            if (!quiet) continue
            val window = cgm.filter { it.measuredAt > d.injectedAt.plus(Duration.ofMinutes(60)) && it.measuredAt <= end }
            val lowest = window.minOfOrNull { it.valueMgDl } ?: continue
            val drop = g0 - lowest
            val expected = d.units * isfMgDl
            if (d.units >= MIN_UNITS_NO_EFFECT && drop < expected * NO_EFFECT_SHARE) {
                flag(d.id, Kind.NO_EFFECT, "после укола глюкоза почти не снизилась — опечатка в дозе или укол не прошёл?", "glucose barely dropped after this shot — a mistyped dose, or it didn't go in?")
            } else if (drop > expected * DROP_TOO_BIG_FACTOR && drop >= DROP_TOO_BIG_MIN_MG_DL) {
                flag(d.id, Kind.DROP_TOO_BIG, "падение намного больше, чем от этой дозы — сенсор завышал или что-то не записано?", "a drop far bigger than this dose explains — the sensor read high, or something unrecorded?")
            }
        }
        return out
    }
}

package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/**
 * Dawn-phenomenon detection from the CGM curve (owner request 2026-11-27): the
 * counter-regulatory hormone rise between ~03:00 and ~08:00 lifts FASTING glucose.
 * Nights with food or an insulin bolus after 22:00 are excluded — their rise is
 * not fasting. Present when the median rise reaches 20 mg/dL (1.1 mmol/L), the
 * classic threshold.
 */
object DawnPhenomenon {
    data class Night(
        val date: LocalDate,
        val at3MgDl: Double,
        val at8MgDl: Double,
        /** at8 − at3, mg/dL. */
        val riseMgDl: Double,
    )

    data class Result(
        val nights: List<Night>,
        /** Median 03→08 rise over the fasted nights, mg/dL; null without usable nights. */
        val medianRiseMgDl: Double?,
        val present: Boolean,
    )

    /** How far a CGM point may sit from 03:00/08:00 to count for that night. */
    private val POINT_TOLERANCE = Duration.ofMinutes(45)
    private val MIN_RISE_MGDL = 20.0

    fun detect(
        cgm: List<Measurement>,
        meals: List<CarbMeal>,
        doses: List<InsulinDose>,
        zone: ZoneId,
        now: Instant,
        lookBackDays: Long = 30,
    ): Result {
        val from = now.minusSeconds(lookBackDays * 86_400)
        val points = cgm
            .filter {
                it.sourceType == MeasurementSource.CGM &&
                    it.usableForAnalysis &&
                    it.measuredAt >= from && it.measuredAt <= now
            }
            .sortedBy { it.measuredAt }
        if (points.isEmpty()) return Result(emptyList(), null, false)

        val firstDay = points.first().measuredAt.atZone(zone).toLocalDate()
        val lastDay = points.last().measuredAt.atZone(zone).toLocalDate()
        val nights = mutableListOf<Night>()
        var day = firstDay
        while (!day.isAfter(lastDay)) {
            val at3 = nearest(points, day.atTime(3, 0).atZone(zone).toInstant())
            val at8 = nearest(points, day.atTime(8, 0).atZone(zone).toInstant())
            if (at3 != null && at8 != null) {
                // Fasting night: nothing eaten or injected from 22:00 the day before
                // until the 08:00 sample.
                val nightStart = day.minusDays(1).atTime(22, 0).atZone(zone).toInstant()
                val fasting = meals.none { it.eatenAt > nightStart && it.eatenAt < at8.measuredAt } &&
                    doses.none { it.injectedAt > nightStart && it.injectedAt < at8.measuredAt }
                if (fasting) {
                    nights.add(Night(day, at3.valueMgDl, at8.valueMgDl, at8.valueMgDl - at3.valueMgDl))
                }
            }
            day = day.plusDays(1)
        }
        val rises = nights.map { it.riseMgDl }.sorted()
        val median = rises.getOrNull(rises.size / 2)
        return Result(nights, median, (median ?: 0.0) >= MIN_RISE_MGDL)
    }

    private fun nearest(points: List<Measurement>, at: Instant): Measurement? =
        points.minByOrNull { abs(Duration.between(at, it.measuredAt).toMillis()) }
            ?.takeIf { Duration.between(at, it.measuredAt).abs() <= POINT_TOLERANCE }

    /** The dawn window in LOCAL hours — when morning insulin resistance is in play. */
    fun inDawnWindow(localHour: Int): Boolean = localHour in 4..9
}

/**
 * The dawn rise as a drift rate for the forecast/dose models (owner request
 * 2026-12-10: «если феномен рассвета ожидаем — пусть учтёт его при дозе»): the median
 * fasted 03→08 rise spread evenly over the 03:00–08:00 window, 0 outside. Null when
 * the phenomenon is not present. [PersonalModel] gives the dawn OWNERSHIP of that
 * window (the basal drift is zeroed there) — the fasting rise is measured directly,
 * not pooled with mixed quiet stretches, and never counted twice.
 */
fun DawnPhenomenon.Result.dawnRate(zone: ZoneId): BasalDriftRate? {
    val rise = medianRiseMgDl ?: return null
    if (!present) return null
    val perHour = rise / 5.0
    return BasalDriftRate { at -> if (at.atZone(zone).hour in 3..7) perHour else 0.0 }
}

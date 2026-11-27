package org.universalcgm.core.charts

import org.universalcgm.core.model.CarbAction
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinAction
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.InsulinProfile
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Action curves drawn under (or over) the glucose chart: insulin activity and carb
 * absorption (owner requests 2026-11-26). One curve per injection/meal — nothing is merged
 * or summed across entries (owner: "чтоб было видно что оба работают"), bolus and basal
 * stay separate, and each family keeps its own color scheme.
 */
enum class CurveFamily {
    /** Insulin activity (glucose-lowering), units/hour. */
    INSULIN,

    /** Carb absorption (glucose-raising), grams/hour. */
    CARBS,
}

data class ActivityCurve(
    val entryId: UUID,
    val family: CurveFamily,
    val name: String,
    /** Color index within the family palette. */
    val colorIndex: Int,
    val amount: Double,
    val at: Instant,
    /** Time of maximal activity (peak). */
    val peakAt: Instant,
    /** Time the action fully ends. */
    val endAt: Instant,
    /** Activity in units/hour (insulin) or grams/hour (carbs), sampled from [at] to [endAt]. */
    val points: List<Pair<Instant, Double>>,
)

data class ActivityOverlay(
    /** One curve per injection/meal, oldest first. */
    val curves: List<ActivityCurve>,
    /** Right edge of the lanes: >= the chart end while anything is still active. */
    val domainEnd: Instant,
    /** "Now" for the marker line (the lane may extend into the future). */
    val now: Instant,
) {
    val insulin: List<ActivityCurve> get() = curves.filter { it.family == CurveFamily.INSULIN }
    val carbs: List<ActivityCurve> get() = curves.filter { it.family == CurveFamily.CARBS }
}

object ActivityOverlayBuilder {

    /** Insulin curves; doses whose action ended before [chartStart] are dropped. */
    fun buildInsulin(
        doses: List<InsulinDose>,
        chartStart: Instant,
        chartEnd: Instant,
        now: Instant,
        english: Boolean = false,
    ): List<ActivityCurve> = doses
        .mapNotNull { dose ->
            val profile = InsulinCatalog.byId(dose.profileId) ?: return@mapNotNull null
            val end = dose.injectedAt + Duration.ofMinutes((profile.delayMinutes + profile.durationMinutes).toLong())
            if (end < chartStart) return@mapNotNull null
            curve(
                entryId = dose.id,
                family = CurveFamily.INSULIN,
                name = if (english) profile.nameEn else profile.name,
                colorIndex = InsulinCatalog.colorIndex(profile.id),
                amount = dose.units,
                at = dose.injectedAt,
                end = end,
                peakMinutes = profile.delayMinutes + profile.peakMinutes,
                totalMinutes = profile.delayMinutes + profile.durationMinutes,
                activityAt = { minutes -> InsulinAction.activityPerHour(profile, minutes) * dose.units },
            )
        }
        .sortedBy { it.at }

    /** Carb absorption curves; meals that finished absorbing before [chartStart] are dropped. */
    fun buildCarbs(
        meals: List<CarbMeal>,
        chartStart: Instant,
        chartEnd: Instant,
        now: Instant,
        english: Boolean = false,
    ): List<ActivityCurve> = meals
        .mapNotNull { meal ->
            val end = meal.eatenAt + Duration.ofMinutes(meal.kind.durationMinutes.toLong())
            if (end < chartStart) return@mapNotNull null
            curve(
                entryId = meal.id,
                family = CurveFamily.CARBS,
                name = meal.foodName ?: (if (english) "Carbs" else "Углеводы"),
                colorIndex = CarbKind.entries.indexOf(meal.kind),
                amount = meal.carbsGrams,
                at = meal.eatenAt,
                end = end,
                peakMinutes = meal.kind.peakMinutes,
                totalMinutes = meal.kind.durationMinutes,
                activityAt = { minutes -> CarbAction.absorptionPerHour(meal.kind, minutes, meal.carbsGrams) },
            )
        }
        .sortedBy { it.at }

    /** Combines the families into one overlay (never sums — curves stay individual). */
    fun combine(
        insulin: List<ActivityCurve>,
        carbs: List<ActivityCurve>,
        chartEnd: Instant,
        now: Instant,
    ): ActivityOverlay? {
        val curves = insulin + carbs
        if (curves.isEmpty()) return null
        // ONE synchronized time axis (owner request 2026-11-26): the lanes share the
        // glucose chart's domain exactly — curves clip at the window edge, and the full
        // peak/end times live in the legend lines under the chart.
        return ActivityOverlay(curves, chartEnd, now)
    }

    private fun curve(
        entryId: UUID,
        family: CurveFamily,
        name: String,
        colorIndex: Int,
        amount: Double,
        at: Instant,
        end: Instant,
        peakMinutes: Int,
        totalMinutes: Int,
        activityAt: (Double) -> Double,
    ): ActivityCurve {
        val step = Duration.ofMinutes((totalMinutes / 120).coerceAtLeast(1).toLong())
        val points = ArrayList<Pair<Instant, Double>>(128)
        var t = at
        while (t <= end) {
            val minutes = Duration.between(at, t).toMillis() / 60_000.0
            points += t to activityAt(minutes)
            t = t + step
        }
        points += end to 0.0
        return ActivityCurve(
            entryId = entryId,
            family = family,
            name = name,
            colorIndex = colorIndex,
            amount = amount,
            at = at,
            peakAt = at + Duration.ofMinutes(peakMinutes.toLong()),
            endAt = end,
            points = points,
        )
    }
}

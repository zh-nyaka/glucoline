package org.universalcgm.core.charts

import org.universalcgm.core.model.InsulinAction
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.InsulinProfile
import java.time.Duration
import java.time.Instant

/**
 * The insulin overlay for the dashboard chart (owner request 2026-11-26): every injection
 * in the visible window becomes its own activity curve — bolus and basal are NEVER merged,
 * so it is visible where their actions overlap (owner: "чтоб было видно что оба работают").
 *
 * The insulin lane's time domain extends past the chart's right edge to the end of the
 * longest still-active injection — the future tail is the point of the feature: "как долго
 * он будет ещё работать".
 */
data class InsulinCurve(
    val doseId: java.util.UUID,
    val profileId: String,
    val name: String,
    /** Stable color index from [InsulinCatalog.colorIndex] (same insulin = same color). */
    val colorIndex: Int,
    val units: Double,
    val injectedAt: Instant,
    /** Time of maximal activity (peak). */
    val peakAt: Instant,
    /** Time the action fully ends. */
    val endAt: Instant,
    /** Activity in units/hour, sampled from [injectedAt] to [endAt]. */
    val points: List<Pair<Instant, Double>>,
)

data class InsulinOverlay(
    /** One curve per injection, oldest first. */
    val curves: List<InsulinCurve>,
    /** Right edge of the insulin lane: >= the chart end while anything is still active. */
    val domainEnd: Instant,
    /** "Now" for the marker line (the lane may extend into the future). */
    val now: Instant,
)

object InsulinOverlayBuilder {

    /**
     * @param doses all stored injections
     * @param chartStart left edge of the glucose chart (curves that ended before it are dropped)
     * @param chartEnd right edge of the glucose chart ("now" in the live view)
     * @param now the actual wall clock (may lag chartEnd on a panned view)
     */
    fun build(
        doses: List<InsulinDose>,
        chartStart: Instant,
        chartEnd: Instant,
        now: Instant,
    ): InsulinOverlay? {
        val visible = doses
            .mapNotNull { dose ->
                val profile = InsulinCatalog.byId(dose.profileId) ?: return@mapNotNull null
                val end = dose.injectedAt + Duration.ofMinutes((profile.delayMinutes + profile.durationMinutes).toLong())
                if (end < chartStart) return@mapNotNull null
                dose to (profile to end)
            }
            .sortedBy { it.first.injectedAt }
        if (visible.isEmpty()) return null
        val domainEnd = visible.maxOf { it.second.second }.coerceAtLeast(chartEnd)
        val curves = visible.map { (dose, pair) ->
            val (profile, end) = pair
            curveFor(dose, profile, end)
        }
        return InsulinOverlay(curves, domainEnd, now)
    }

    private fun curveFor(dose: InsulinDose, profile: InsulinProfile, end: Instant): InsulinCurve {
        val step = Duration.ofMinutes(((profile.delayMinutes + profile.durationMinutes) / 120).coerceAtLeast(1).toLong())
        val points = ArrayList<Pair<Instant, Double>>(128)
        var t = dose.injectedAt
        while (t <= end) {
            val minutes = Duration.between(dose.injectedAt, t).toMillis() / 60_000.0
            points += t to InsulinAction.activityPerHour(profile, minutes) * dose.units
            t = t + step
        }
        // Always include the exact end (activity is zero there and beyond).
        points += end to 0.0
        return InsulinCurve(
            doseId = dose.id,
            profileId = profile.id,
            name = profile.name,
            colorIndex = InsulinCatalog.colorIndex(profile.id),
            units = dose.units,
            injectedAt = dose.injectedAt,
            peakAt = dose.injectedAt + Duration.ofMinutes((profile.delayMinutes + profile.peakMinutes).toLong()),
            endAt = end,
            points = points,
        )
    }
}

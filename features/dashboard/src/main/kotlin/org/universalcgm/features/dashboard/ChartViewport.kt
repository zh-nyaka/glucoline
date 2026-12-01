package org.universalcgm.features.dashboard

import kotlinx.coroutines.flow.MutableStateFlow
import org.universalcgm.core.charts.TimeWindow
import java.time.Clock
import java.time.Duration

/**
 * The chart viewport ([SRP]): the selected time window plus its panned right edge (null =
 * live "now"). Horizontal dragging pans back through history (owner request 2026-11-26);
 * selecting a window resets to live; paging jumps the whole window. Panning is clamped to
 * the past 400 days and, ahead, to [frontEdge] — the end of the last bolus / meal action or
 * of the forecast (owner request 2026-12-01: «двигать график вперёд-назад пальцем»).
 */
internal class ChartViewport(
    val window: MutableStateFlow<TimeWindow>,
    val windowEnd: MutableStateFlow<java.time.Instant?>,
    private val clock: Clock,
    /** The latest front edge from the built state; null = now. */
    private val frontEdge: () -> java.time.Instant? = { null },
) {
    fun select(w: TimeWindow) {
        window.value = w
        windowEnd.value = null
    }

    /** Positive millis pan further into the past, negative towards the front edge; clamped. */
    fun panBy(deltaMillis: Long) {
        if (deltaMillis == 0L) return
        val now = clock.instant()
        val current = windowEnd.value ?: now
        val target = current.minusMillis(deltaMillis)
        windowEnd.value = clamp(target, now)
    }

    /** Calendar-style paging: jump the whole window back/forward by its duration. */
    fun page(forward: Boolean) {
        val now = clock.instant()
        val current = windowEnd.value ?: now
        val step = window.value.duration
        val target = if (forward) current.plus(step) else current.minus(step)
        windowEnd.value = clamp(target, now)
    }

    /** Back to the live edge after panning. */
    fun resetToNow() {
        windowEnd.value = null
    }

    private fun clamp(target: java.time.Instant, now: java.time.Instant): java.time.Instant {
        val floor = now.minus(Duration.ofDays(400))
        val ceiling = maxOf(now, frontEdge() ?: now)
        return when {
            target >= ceiling -> ceiling
            target <= floor -> floor
            else -> target
        }
    }
}

package org.universalcgm.features.dashboard

import kotlinx.coroutines.flow.MutableStateFlow
import org.universalcgm.core.charts.TimeWindow
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** Owner request 2026-12-01: drag back and forth; ahead only up to the front edge. */
class ChartViewportTest {
    private val now = Instant.parse("2026-12-01T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Test
    fun `dragging ahead stops at the front edge, back goes into history`() {
        val end = MutableStateFlow<Instant?>(null)
        val front = now.plusSeconds(3 * 3600)
        val v = ChartViewport(MutableStateFlow(TimeWindow.H6), end, clock) { front }
        v.panBy(-10 * 3600_000L) // 10 h ahead — more than there is
        assertEquals(front, end.value)
        v.panBy(5 * 3600_000L) // 5 h back
        assertEquals(front.minusSeconds(5 * 3600), end.value)
    }

    @Test
    fun `with nothing ahead the edge is now`() {
        val end = MutableStateFlow<Instant?>(null)
        val v = ChartViewport(MutableStateFlow(TimeWindow.H6), end, clock) { null }
        v.panBy(-3600_000L)
        assertEquals(now, end.value)
    }
}

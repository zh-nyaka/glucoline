package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AlarmQuietTest {
    private val raised = Instant.parse("2026-12-01T06:25:00Z")
    private val ack = raised.plusSeconds(60)
    private val now = raised.plus(Duration.ofMinutes(20))
    private val bolus = InsulinDose(UUID.randomUUID(), raised.plusSeconds(180), "fiasp", 3.0)
    private val sugar = CarbMeal(UUID.randomUUID(), raised.plusSeconds(120), 15.0, CarbKind.FAST)

    /** A forecast falling/rising linearly from [start] by [perMin] for 2 h. */
    private fun forecast(start: Double, perMin: Double) = (0..120 step 5).map { GlucosePoint(it, start + perMin * it) }

    private fun high(
        nowMgDl: Double = 210.0,
        f: List<GlucosePoint>? = forecast(210.0, -1.0),
        doses: List<InsulinDose> = listOf(bolus),
        acknowledged: Instant? = ack,
        at: Instant = now,
    ) = AlarmQuiet.decide(AlarmQuiet.Kind.HIGH, raised, acknowledged, 200.0, nowMgDl, -1.0, at, doses, emptyList(), f, 70.0, 180.0)

    @Test
    fun `treated and settling within the hour - stay quiet`() {
        val d = high()
        assertTrue(d.quiet, d.toString())
        assertEquals(30, d.settlesInMinutes) // 210 − 30 = 180
    }

    @Test
    fun `no reaction or no treatment - the alarm repeats`() {
        assertEquals(AlarmQuiet.Reason.NOT_ACKNOWLEDGED, high(acknowledged = null).reason)
        assertEquals(AlarmQuiet.Reason.NO_TREATMENT, high(doses = emptyList()).reason)
    }

    @Test
    fun `catastrophes break through`() {
        // +5 mmol/L since the acknowledgement.
        assertEquals(AlarmQuiet.Reason.RISING_FAST, high(nowMgDl = 291.0, f = forecast(291.0, -1.0)).reason)
        // Dangerous level.
        assertEquals(AlarmQuiet.Reason.URGENT_LEVEL, high(nowMgDl = 305.0).reason)
        // The bolus obviously isn't enough: the forecast stays high past the hour.
        assertEquals(AlarmQuiet.Reason.NOT_SETTLING, high(f = forecast(210.0, -0.2)).reason)
        // Too long since the treatment.
        assertEquals(AlarmQuiet.Reason.TOO_LONG, high(at = raised.plus(Duration.ofHours(3))).reason)
        // No forecast — no guessing.
        assertEquals(AlarmQuiet.Reason.NO_FORECAST, high(f = null).reason)
    }

    @Test
    fun `a treated low waits unless it keeps falling`() {
        fun low(nowMgDl: Double, trend: Double, f: List<GlucosePoint>) =
            AlarmQuiet.decide(AlarmQuiet.Kind.LOW, raised, ack, 65.0, nowMgDl, trend, now, emptyList(), listOf(sugar), f, 70.0, 180.0)
        assertTrue(low(66.0, 1.0, forecast(66.0, 1.0)).quiet)
        assertEquals(AlarmQuiet.Reason.FALLING_FAST, low(62.0, -2.5, forecast(62.0, 1.0)).reason)
        assertEquals(AlarmQuiet.Reason.URGENT_LEVEL, low(52.0, 0.0, forecast(52.0, 1.0)).reason)
        // Forecast dips into danger on the way.
        assertEquals(AlarmQuiet.Reason.NOT_SETTLING, low(66.0, 0.0, forecast(66.0, -0.3)).reason)
    }
}

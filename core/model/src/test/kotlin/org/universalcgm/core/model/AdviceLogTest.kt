package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AdviceLogTest {
    private val t0 = Instant.parse("2026-12-01T10:00:00Z")

    private fun cgm(minute: Long, mgDl: Double) = Measurement(
        UUID.randomUUID(), t0.plusSeconds(minute * 60), null, t0.plusSeconds(minute * 60), mgDl,
        MeasurementSource.CGM, "test", null, QualityStatus.UNVERIFIED, null, null,
    )

    @Test
    fun `an entry survives the storage line`() {
        val e = AdviceLogEntry(
            t0, AdviceLogEntry.Source.MEAL_PLAN, 106.0, mapOf(30 to 120.5, 60 to 150.0),
            advice = "plan\twith tab", units = 6.0, shots = listOf(0 to 4.0, 105 to 2.0), mealOffsetMinutes = 15, carbsGrams = 45.0,
        )
        assertEquals(e.copy(advice = "plan with tab"), AdviceLog.decode(AdviceLog.encode(e)))
        assertNull(AdviceLog.decode("garbage"))
    }

    @Test
    fun `bias says which way reality went`() {
        // Forecast 150 at +60, reality 230: under-forecast by 80 → bias +80.
        val e = AdviceLogEntry(t0, AdviceLogEntry.Source.MEAL_PLAN, 106.0, mapOf(60 to 150.0, 120 to 140.0))
        val rows = ForecastAudit.evaluate(listOf(e), listOf(cgm(0, 106.0), cgm(60, 230.0), cgm(120, 120.0)))
        assertEquals(2, rows.size)
        assertEquals(80.0, rows[0].biasMgDl, 1e-9)
        assertEquals(80.0, rows[0].maeMgDl, 1e-9)
        assertEquals(-20.0, rows[1].biasMgDl, 1e-9)
    }

    @Test
    fun `no CGM at the horizon - not counted yet`() {
        val e = AdviceLogEntry(t0, AdviceLogEntry.Source.DASHBOARD, 106.0, mapOf(240 to 150.0))
        assertEquals(emptyList(), ForecastAudit.evaluate(listOf(e), listOf(cgm(0, 106.0))))
    }
}

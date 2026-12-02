package org.universalcgm.core.export

import org.universalcgm.core.model.AdviceLogEntry
import org.universalcgm.core.model.ForecastAudit
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForecastLogCsvExporterTest {
    private val msk = ZoneOffset.ofHours(3)

    @Test
    fun `one row per forecast point, error is actual minus forecast`() {
        val e = AdviceLogEntry(
            Instant.parse("2026-12-01T10:00:00Z"), AdviceLogEntry.Source.MEAL_PLAN, 108.1, mapOf(60 to 144.1),
            advice = "Гранола", units = 6.0, shots = listOf(0 to 6.0), mealOffsetMinutes = 15, carbsGrams = 30.0,
        )
        val out = StringWriter()
        ForecastLogCsvExporter(CsvDialect.EXCEL_RU, msk).write(listOf(ForecastAudit.Point(e, 60, 144.1, 234.2)), out)
        val lines = out.toString().removePrefix(MeasurementCsvExporter.BOM).trim().lines()
        assertEquals(2, lines.size)
        assertEquals(
            "1;2026-12-01T10:00:00Z;2026-12-01T13:00:00+03:00;meal_plan;6,0;Гранола;6,0;+0min:6,0U;15;30,0;60;2026-12-01T14:00:00+03:00;8,0;13,0;5,0",
            lines[1],
        )
    }

    @Test
    fun `local time keeps three fraction digits`() {
        assertEquals("2026-12-02T07:32:41.560+03:00", Csv.localTime(Instant.parse("2026-12-02T04:32:41.560Z"), msk))
        assertTrue(Csv.localTime(Instant.parse("2026-12-02T04:32:41Z"), msk).endsWith(":41+03:00"))
    }
}

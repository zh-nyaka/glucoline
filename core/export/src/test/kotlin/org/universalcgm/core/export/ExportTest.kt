package org.universalcgm.core.export

import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.GlucoseConversion
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExportTest {
    private val id = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun manual(note: String? = null, offset: ZoneOffset? = ZoneOffset.ofHours(3)) = Measurement(
        id = id,
        measuredAt = Instant.parse("2026-11-24T09:30:00Z"),
        measuredAtOffset = offset,
        receivedAt = Instant.parse("2026-11-24T09:31:05Z"),
        valueMgDl = GlucoseConversion.mmolToMgDl(5.6),
        sourceType = MeasurementSource.MANUAL_METER,
        sourceDriverId = Measurement.MANUAL_DRIVER_ID,
        qualityStatus = QualityStatus.UNVERIFIED,
        note = note,
    )

    private fun export(list: List<Measurement>, dialect: CsvDialect = CsvDialect.STANDARD): List<String> {
        val w = StringWriter()
        MeasurementCsvExporter(dialect, ZoneId.of("Europe/Moscow")).write(list, w)
        val text = w.toString()
        assertTrue(text.startsWith("﻿"))
        assertTrue(text.endsWith("\r\n"))
        return text.removePrefix("﻿").removeSuffix("\r\n").split("\r\n")
    }

    @Test
    fun writesHeaderAndRowWithTimestampsUnitsSource() {
        val lines = export(listOf(manual()))
        assertEquals(MeasurementCsvExporter.HEADER.joinToString(","), lines[0])
        assertEquals(
            "1,00000000-0000-0000-0000-000000000001,2026-11-24T09:30:00Z,2026-11-24T12:30:00+03:00," +
                "24.11.2026 12:30,2026-11-24T09:31:05Z,100.9,5.6,MANUAL_METER,CAPILLARY_BLOOD,manual,,UNVERIFIED,,",
            lines[1],
        )
    }

    @Test
    fun excelRuDialectUsesSemicolonAndDecimalComma() {
        val lines = export(listOf(manual()), CsvDialect.EXCEL_RU)
        assertTrue(lines[0].startsWith("schema_version;id;"))
        assertTrue(lines[1].contains(";100,9;5,6;"))
    }

    @Test
    fun fallsBackToZoneWhenOffsetUnknown() {
        val line = export(listOf(manual(offset = null)))[1]
        assertTrue(line.contains("2026-11-24T12:30:00+03:00"))
    }

    @Test
    fun escapesQuotesDelimitersAndNewlines() {
        val lines = export(listOf(manual(note = "после \"еды\", 2 ч\nпроверка")))
        val body = lines.drop(1).joinToString("\r\n")
        assertTrue(body.endsWith(",\"после \"\"еды\"\", 2 ч\nпроверка\""))
    }

    @Test
    fun neutralizesFormulaInjection() {
        val line = export(listOf(manual(note = "=HYPERLINK(\"x\")")))[1]
        assertTrue(line.endsWith(",\"'=HYPERLINK(\"\"x\"\")\""))
        assertEquals("'-5", Csv.neutralizeFormula("-5"))
        assertEquals("ok", Csv.neutralizeFormula("ok"))
    }

    @Test
    fun sortsByMeasurementTime() {
        val later = manual().copy(id = UUID.randomUUID(), measuredAt = Instant.parse("2026-11-24T10:00:00Z"))
        val lines = export(listOf(later, manual()))
        assertTrue(lines[1].contains(id.toString()))
    }

    @Test
    fun refusesDemoData() {
        val demo = manual().copy(sourceType = MeasurementSource.DEMO, note = null)
        assertFailsWith<IllegalArgumentException> { MeasurementCsvExporter().write(listOf(demo), StringWriter()) }
    }

    @Test
    fun diagnosticReportRedactsByDefault() {
        val events = listOf(
            DiagnosticEvent(
                at = Instant.parse("2026-11-24T09:00:00Z"),
                category = DiagnosticCategory.NFC,
                severity = DiagnosticSeverity.INFO,
                code = "nfc.tag_detected",
                details = mapOf("tech" to "NfcV", "tag" to "ab12cd34", "evil" to "a\nb"),
                sensitiveKeys = setOf("tag"),
            ),
        )
        val redacted = DiagnosticReportFormatter.format(events, Instant.EPOCH, "0.1.0", 34, includePseudonyms = false)
        assertFalse(redacted.contains("ab12cd34"))
        assertTrue(redacted.contains("2026-11-24T09:00:00Z INFO NFC nfc.tag_detected evil=a b tag=[redacted] tech=NfcV"))
        assertTrue(redacted.contains("pseudonyms: redacted"))
        val included = DiagnosticReportFormatter.format(events, Instant.EPOCH, "0.1.0", 34, includePseudonyms = true)
        assertTrue(included.contains("tag=ab12cd34"))
    }

    @Test
    fun `the data summary goes into the header, one line each`() {
        val text = DiagnosticReportFormatter.format(
            emptyList(), Instant.EPOCH, "0.1.0", 34, includePseudonyms = false,
            dataSummary = listOf("data_cgm_full_days_12h: 3", "data_meals: 7\nx"),
        )
        val header = text.substringBefore("---")
        assertTrue("data_cgm_full_days_12h: 3\n" in header)
        assertTrue("data_meals: 7 x\n" in header)
    }
}

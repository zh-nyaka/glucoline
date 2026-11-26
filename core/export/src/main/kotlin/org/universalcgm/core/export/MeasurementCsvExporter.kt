package org.universalcgm.core.export

import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import java.io.Writer
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Writes measurements as CSV, one row per measurement. Schema: docs/CSV_SCHEMA.md.
 *
 * - UTF-8 with BOM (so Excel detects the encoding); CRLF line endings.
 * - `measured_at_utc`/`received_at_utc`: ISO 8601 instants in UTC (`Z`).
 * - `measured_at_local`: ISO 8601 with the offset that was in effect on the device when the
 *   value was recorded (falls back to [fallbackZone] for legacy rows).
 * - DEMO values are refused: synthetic data must never leave the app looking like real data.
 */
class MeasurementCsvExporter(
    private val dialect: CsvDialect = CsvDialect.STANDARD,
    private val fallbackZone: ZoneId = ZoneId.systemDefault(),
    /** Locale for the display column (owner request 2026-11-26: dates in the app's language). */
    private val locale: java.util.Locale = java.util.Locale.getDefault(),
) {
    fun write(measurements: List<Measurement>, out: Writer) {
        require(measurements.none { it.sourceType == MeasurementSource.DEMO }) { "demo data cannot be exported" }
        out.write(BOM)
        writeRow(out, HEADER)
        for (m in measurements.sortedBy { it.measuredAt }) {
            val offset = m.measuredAtOffset ?: fallbackZone.rules.getOffset(m.measuredAt)
            writeRow(
                out,
                listOf(
                    SCHEMA_VERSION,
                    m.id.toString(),
                    DateTimeFormatter.ISO_INSTANT.format(m.measuredAt),
                    DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(m.measuredAt.atOffset(offset)),
                    // Owner request 2026-11-26: human-readable date in the app's locale
                    // (ru → "26.11.2026 14:30", en → "Nov 26, 2026 2:30 PM").
                    m.measuredAt.atZone(fallbackZone).format(
                        DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withLocale(locale),
                    ),
                    DateTimeFormatter.ISO_INSTANT.format(m.receivedAt),
                    number(m.valueMgDl),
                    number(GlucoseUnit.MMOL_L.fromMgDl(m.valueMgDl)),
                    m.sourceType.name,
                    m.sourceType.sampleKind.name,
                    Csv.neutralizeFormula(m.sourceDriverId),
                    Csv.neutralizeFormula(m.sessionRef.orEmpty()),
                    m.qualityStatus.name,
                    m.trend?.name.orEmpty(),
                    Csv.neutralizeFormula(m.note.orEmpty()),
                ),
            )
        }
        out.flush()
    }

    /** Both units with one decimal (mg/dL keeps the precision of mmol/L input). */
    private fun number(value: Double): String =
        BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).toPlainString().replace('.', dialect.decimalMark)

    private fun writeRow(out: Writer, cells: List<String>) {
        out.write(cells.joinToString(dialect.delimiter.toString()) { Csv.escape(it, dialect.delimiter) })
        out.write("\r\n")
    }

    companion object {
        const val SCHEMA_VERSION = "1"
        const val BOM = "﻿"
        val HEADER = listOf(
            "schema_version",
            "id",
            "measured_at_utc",
            "measured_at_local",
            "measured_at_display",
            "received_at_utc",
            "value_mg_dl",
            "value_mmol_l",
            "source_type",
            "sample_kind",
            "source_driver_id",
            "session_ref",
            "quality_status",
            "trend",
            "note",
        )
    }
}

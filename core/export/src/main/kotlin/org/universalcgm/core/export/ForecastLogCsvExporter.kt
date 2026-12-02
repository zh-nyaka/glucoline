package org.universalcgm.core.export

import org.universalcgm.core.model.ForecastAudit
import org.universalcgm.core.model.GlucoseConversion.mgDlToMmol
import java.io.Writer
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The forecast & advice log next to what happened (owner request 2026-12-02): one row per
 * logged forecast point — when it was made, from where, what was advised, the forecast for
 * that horizon and the CGM that came. `error_mmol_l` = actual − forecast: > 0 means reality
 * ran higher than forecast. Empty `actual_*` = the time has not come yet or no CGM then.
 */
class ForecastLogCsvExporter(
    private val dialect: CsvDialect = CsvDialect.STANDARD,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    fun write(points: List<ForecastAudit.Point>, out: Writer) {
        out.write(MeasurementCsvExporter.BOM)
        writeRow(out, HEADER)
        points.sortedWith(compareBy({ it.entry.at }, { it.horizonMin })).forEach { p ->
            val e = p.entry
            writeRow(
                out,
                listOf(
                    SCHEMA_VERSION,
                    DateTimeFormatter.ISO_INSTANT.format(e.at),
                    Csv.localTime(e.at, zone),
                    e.source.id,
                    mmol(e.glucoseMgDl),
                    Csv.neutralizeFormula(e.advice),
                    e.units?.let { number(it, 1) }.orEmpty(),
                    e.shots.joinToString(" ") { "+${it.first}min:${number(it.second, 1)}U" },
                    e.mealOffsetMinutes?.toString().orEmpty(),
                    e.carbsGrams?.let { number(it, 1) }.orEmpty(),
                    p.horizonMin.toString(),
                    Csv.localTime(e.at.plus(Duration.ofMinutes(p.horizonMin.toLong())), zone),
                    mmol(p.predictedMgDl),
                    p.actualMgDl?.let(::mmol).orEmpty(),
                    p.actualMgDl?.let { number(mgDlToMmol(it) - mgDlToMmol(p.predictedMgDl), 1) }.orEmpty(),
                ),
            )
        }
        out.flush()
    }

    private fun mmol(mgDl: Double) = number(mgDlToMmol(mgDl), 1)

    private fun number(value: Double, scale: Int): String =
        BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP).toPlainString().replace('.', dialect.decimalMark)

    private fun writeRow(out: Writer, cells: List<String>) {
        out.write(cells.joinToString(dialect.delimiter.toString()) { Csv.escape(it, dialect.delimiter) })
        out.write("\r\n")
    }

    companion object {
        const val SCHEMA_VERSION = "1"
        val HEADER = listOf(
            "schema_version",
            "logged_at_utc",
            "logged_at_local",
            "source",
            "glucose_mmol_l",
            "advice",
            "advised_units",
            "shots",
            "meal_offset_min",
            "carbs_g",
            "horizon_min",
            "target_at_local",
            "forecast_mmol_l",
            "actual_mmol_l",
            "error_mmol_l",
        )
    }
}

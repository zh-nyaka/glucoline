package org.universalcgm.core.export

import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.Workout
import java.io.Writer
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Writes the diary records — insulin doses, meals, workouts — as ONE CSV, one row per
 * record, sorted by time (owner request 2026-12-01: with the glucose CSV it is enough to
 * re-run the basal / ISF / carb-ratio analysis outside the phone). Schema:
 * docs/CSV_SCHEMA.md, «Records».
 *
 * The [HEADER] is the union of the three kinds; a row fills only its kind's columns.
 */
class RecordsCsvExporter(
    private val dialect: CsvDialect = CsvDialect.STANDARD,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    fun write(doses: List<InsulinDose>, meals: List<CarbMeal>, workouts: List<Workout>, out: Writer) {
        out.write(MeasurementCsvExporter.BOM)
        writeRow(out, HEADER)
        val rows = doses.map { it.injectedAt to doseRow(it) } +
            meals.map { it.eatenAt to mealRow(it) } +
            workouts.map { it.at to workoutRow(it) }
        rows.sortedBy { it.first }.forEach { writeRow(out, it.second) }
        out.flush()
    }

    private fun doseRow(d: InsulinDose): List<String> {
        val profile = InsulinCatalog.byId(d.profileId)
        return row(
            "insulin", d.id.toString(), d.injectedAt,
            "insulin_id" to d.profileId,
            "insulin_kind" to profile?.kind?.name.orEmpty(),
            "insulin_role" to when (profile?.kind?.bolus) { true -> "bolus"; false -> "basal"; null -> "" },
            "units" to number(d.units, 2),
        )
    }

    private fun mealRow(m: CarbMeal): List<String> = row(
        "meal", m.id.toString(), m.eatenAt,
        "carbs_g" to number(m.carbsGrams, 1),
        "carb_kind" to m.kind.id,
        "protein_g" to number(m.proteinGrams, 1),
        "fat_g" to number(m.fatGrams, 1),
        "food_name" to Csv.neutralizeFormula(m.foodName.orEmpty()),
    )

    private fun workoutRow(w: Workout): List<String> = row(
        "workout", w.id.toString(), w.at,
        "workout_type" to w.type.name,
        "duration_min" to w.durationMinutes.toString(),
    )

    private fun row(kind: String, id: String, at: Instant, vararg cells: Pair<String, String>): List<String> {
        val byColumn = mapOf(
            "schema_version" to SCHEMA_VERSION,
            "record_type" to kind,
            "id" to id,
            "at_utc" to DateTimeFormatter.ISO_INSTANT.format(at),
            "at_local" to DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(at.atZone(zone).toOffsetDateTime()),
        ) + cells
        return HEADER.map { byColumn[it].orEmpty() }
    }

    private fun number(value: Double, scale: Int): String =
        BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            .replace('.', dialect.decimalMark)

    private fun writeRow(out: Writer, cells: List<String>) {
        out.write(cells.joinToString(dialect.delimiter.toString()) { Csv.escape(it, dialect.delimiter) })
        out.write("\r\n")
    }

    companion object {
        const val SCHEMA_VERSION = "1"
        val HEADER = listOf(
            "schema_version",
            "record_type",
            "id",
            "at_utc",
            "at_local",
            "insulin_id",
            "insulin_kind",
            "insulin_role",
            "units",
            "carbs_g",
            "carb_kind",
            "protein_g",
            "fat_g",
            "food_name",
            "workout_type",
            "duration_min",
        )
    }
}

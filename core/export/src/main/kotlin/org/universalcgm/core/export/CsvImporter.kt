package org.universalcgm.core.export

import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.core.model.TrendDirection
import org.universalcgm.core.model.Workout
import org.universalcgm.core.model.WorkoutType
import java.io.Reader
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Imports the CSVs [MeasurementCsvExporter]/[RecordsCsvExporter] wrote — the restore half
 * of the export pair (owner request 2026-12-15: «хочу иметь возможность импортировать
 * данные, которые выгружали ранее»). Same schema, same dialects; UUIDs travel in the
 * `id` column, so a re-import replaces instead of duplicating.
 */
class CsvImporter(
    private val fallbackZone: ZoneId = ZoneId.systemDefault(),
) {
    data class Imported(
        val measurements: List<Measurement>,
        val doses: List<InsulinDose>,
        val meals: List<CarbMeal>,
        val workouts: List<Workout>,
    ) {
        val total: Int get() = measurements.size + doses.size + meals.size + workouts.size
    }

    /** Detects the file type from the header and parses. */
    fun import(input: Reader): Imported {
        val text = input.readText().removePrefix(MeasurementCsvExporter.BOM)
        val delimiter = if (text.contains(";")) ';' else ','
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.size < 2) return Imported(emptyList(), emptyList(), emptyList(), emptyList())
        val header = split(lines[0], delimiter)
        return when {
            header.contains("measured_at_utc") -> parseMeasurements(lines, header, delimiter)
            header.contains("record_type") -> parseRecords(lines, header, delimiter)
            else -> Imported(emptyList(), emptyList(), emptyList(), emptyList())
        }
    }

    private fun parseMeasurements(lines: List<String>, header: List<String>, delimiter: Char): Imported {
        val idx = header.withIndex().associate { it.value to it.index }
        val measurements = lines.drop(1).mapNotNull { line ->
            val cells = split(line, delimiter)
            val at = cells.getOrNull(idx["measured_at_utc"] ?: return@mapNotNull null)
                ?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return@mapNotNull null
            val mgdl = cells.getOrNull(idx["value_mg_dl"] ?: return@mapNotNull null)
                ?.let { parseDouble(it) } ?: return@mapNotNull null
            val id = cells.getOrNull(idx["id"] ?: return@mapNotNull null)
                ?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: UUID.randomUUID()
            val source = cells.getOrNull(idx["source_type"] ?: return@mapNotNull null)
                ?.let { runCatching { MeasurementSource.valueOf(it) }.getOrNull() }
                ?: MeasurementSource.CGM
            val quality = cells.getOrNull(idx["quality_status"] ?: 2)
                ?.let { runCatching { QualityStatus.valueOf(it) }.getOrNull() }
                ?: QualityStatus.UNVERIFIED
            val trend = cells.getOrNull(idx["trend"] ?: -1)
                ?.takeIf { it.isNotBlank() }
                ?.let { runCatching { TrendDirection.valueOf(it) }.getOrNull() }
            val note = cells.getOrNull(idx["note"] ?: -1)?.takeIf { it.isNotBlank() }
            Measurement(
                id = id,
                measuredAt = at,
                measuredAtOffset = fallbackZone.rules.getOffset(at),
                receivedAt = at,
                valueMgDl = mgdl,
                sourceType = source,
                sourceDriverId = cells.getOrNull(idx["source_driver_id"] ?: -1).orEmpty(),
                sessionRef = null,
                qualityStatus = quality,
                trend = trend,
                note = note,
            )
        }
        return Imported(measurements, emptyList(), emptyList(), emptyList())
    }

    private fun parseRecords(lines: List<String>, header: List<String>, delimiter: Char): Imported {
        val idx = header.withIndex().associate { it.value to it.index }
        val doses = mutableListOf<InsulinDose>()
        val meals = mutableListOf<CarbMeal>()
        val workouts = mutableListOf<Workout>()
        for (line in lines.drop(1)) {
            val cells = split(line, delimiter)
            val kind = cells.getOrNull(idx["record_type"] ?: continue) ?: continue
            val id = cells.getOrNull(idx["id"] ?: continue)
                ?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: UUID.randomUUID()
            val at = cells.getOrNull(idx["at_utc"] ?: continue)
                ?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: continue
            when (kind) {
                "insulin" -> {
                    val units = cells.getOrNull(idx["units"] ?: continue)
                        ?.let { parseDouble(it) } ?: continue
                    val profileId = cells.getOrNull(idx["insulin_id"] ?: -1) ?: "aspart"
                    doses.add(InsulinDose(id, at, profileId, units))
                }
                "meal" -> {
                    val carbs = cells.getOrNull(idx["carbs_g"] ?: continue)
                        ?.let { parseDouble(it) } ?: continue
                    val kindId = cells.getOrNull(idx["carb_kind"] ?: -1) ?: "medium"
                    val protein = cells.getOrNull(idx["protein_g"] ?: -1)?.let { parseDouble(it) } ?: 0.0
                    val fat = cells.getOrNull(idx["fat_g"] ?: -1)?.let { parseDouble(it) } ?: 0.0
                    val foodName = cells.getOrNull(idx["food_name"] ?: -1)?.takeIf { it.isNotBlank() }
                    meals.add(CarbMeal(id, at, carbs, CarbKind.entries.find { it.id == kindId } ?: CarbKind.MEDIUM, foodName, protein, fat))
                }
                "workout" -> {
                    val type = cells.getOrNull(idx["workout_type"] ?: -1)
                        ?.let { runCatching { WorkoutType.valueOf(it) }.getOrNull() } ?: WorkoutType.CARDIO
                    val minutes = cells.getOrNull(idx["duration_min"] ?: -1)?.toIntOrNull() ?: 60
                    workouts.add(Workout(type, at, minutes))
                }
            }
        }
        return Imported(emptyList(), doses, meals, workouts)
    }

    /** Splits a CSV line, respecting quoted cells. */
    private fun split(line: String, delimiter: Char): List<String> {
        val cells = mutableListOf<String>()
        var cell = StringBuilder()
        var inQuotes = false
        for (c in line) {
            when {
                c == '"' -> inQuotes = !inQuotes
                c == delimiter && !inQuotes -> {
                    cells.add(cell.toString())
                    cell = StringBuilder()
                }
                else -> cell.append(c)
            }
        }
        cells.add(cell.toString())
        return cells
    }

    /** Handles both decimal marks (`,` and `.`). */
    private fun parseDouble(text: String): Double? =
        text.trim().replace(',', '.').toDoubleOrNull()
}

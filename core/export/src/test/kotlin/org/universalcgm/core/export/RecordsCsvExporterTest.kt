package org.universalcgm.core.export

import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.Workout
import org.universalcgm.core.model.WorkoutType
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecordsCsvExporterTest {
    private val t = Instant.parse("2026-11-30T09:00:00Z")

    private fun export(dialect: CsvDialect = CsvDialect.STANDARD): List<String> {
        val w = StringWriter()
        RecordsCsvExporter(dialect, ZoneId.of("Europe/Moscow")).write(
            doses = listOf(
                InsulinDose(UUID.randomUUID(), t.plusSeconds(600), "aspart", 4.5),
                InsulinDose(UUID.randomUUID(), t.minusSeconds(3600), "tresiba", 18.0),
            ),
            meals = listOf(CarbMeal(UUID.randomUUID(), t, 45.5, CarbKind.MEDIUM, "=Овсянка", proteinGrams = 10.0)),
            workouts = listOf(Workout(WorkoutType.CARDIO, t.plusSeconds(7200), 40)),
            out = w,
        )
        val text = w.toString()
        assertTrue(text.startsWith("﻿"))
        return text.removePrefix("﻿").split("\r\n").filter { it.isNotEmpty() }
    }

    @Test
    fun `one sorted table of doses, meals and workouts`() {
        val lines = export()
        assertEquals(RecordsCsvExporter.HEADER.joinToString(","), lines[0])
        val rows = lines.drop(1).map { it.split(",") }
        val col = RecordsCsvExporter.HEADER.withIndex().associate { (i, name) -> name to i }
        assertEquals(listOf("insulin", "meal", "insulin", "workout"), rows.map { it[col.getValue("record_type")] })

        val basal = rows[0]
        assertEquals("tresiba", basal[col.getValue("insulin_id")])
        assertEquals("basal", basal[col.getValue("insulin_role")])
        assertEquals("18", basal[col.getValue("units")])
        assertEquals("2026-11-30T11:00:00+03:00", basal[col.getValue("at_local")])

        val meal = rows[1]
        assertEquals("45.5", meal[col.getValue("carbs_g")])
        assertEquals("medium", meal[col.getValue("carb_kind")])
        // A food name starting with = must not run as a spreadsheet formula.
        assertEquals("'=Овсянка", meal[col.getValue("food_name")])
        assertEquals("", meal[col.getValue("units")])

        assertEquals("bolus", rows[2][col.getValue("insulin_role")])
        assertEquals("4.5", rows[2][col.getValue("units")])
        assertEquals("40", rows[3][col.getValue("duration_min")])
    }

    @Test
    fun `excel dialect uses semicolons and decimal commas`() {
        val lines = export(CsvDialect.EXCEL_RU)
        assertTrue(lines[0].contains(';'))
        assertTrue(lines.any { "4,5" in it.split(';') })
    }
}

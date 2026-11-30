package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pins the health-metrics wording (owner request 2026-11-30): «запоминать данные,
 * отслеживать динамику, и если пришло время проверить — подписать а ля "проверить через
 * 2 недели"». Pure date/wording logic — the exact strings the cards show.
 */
class HealthScheduleTest {
    private val now = Instant.parse("2026-11-30T12:00:00Z")

    @Test
    fun `next check hint counts down in human units`() {
        // 2.5 months since the last 3-month check → 15 days left → «через 2 недели».
        val latest = Instant.parse("2026-09-15T12:00:00Z")
        assertEquals("проверить через 2 недели", HealthSchedule.nextCheckHint(latest, 3, now, english = false))
        assertEquals("recheck in 2 weeks", HealthSchedule.nextCheckHint(latest, 3, now, english = true))
        // A month out reads as a month, not «4 недели».
        val twoMonthsLeft = now.minusSeconds(60L * 60 * 24 * 30) // 3-month check, 60 days left
        assertEquals("проверить через 2 месяца", HealthSchedule.nextCheckHint(twoMonthsLeft, 3, now, english = false))
        val exactlyMonth = now.minusSeconds(60L * 60 * 24 * 60) // 30 days left
        assertEquals("проверить через 1 месяц", HealthSchedule.nextCheckHint(exactlyMonth, 3, now, english = false))
        // Days for short spans.
        val daysLeft = now.minusSeconds(60L * 60 * 24 * 87) // 2026-09-04 + 3 months = 12-04 → 4 days
        assertEquals("проверить через 4 дня", HealthSchedule.nextCheckHint(daysLeft, 3, now, english = false))
    }

    @Test
    fun `overdue hint says how late`() {
        // Last check 2026-08-01 + 3 months = 2026-11-01 → 29 days late.
        val latest = Instant.parse("2026-08-01T12:00:00Z")
        assertEquals("пора проверить (опоздание 4 недели)", HealthSchedule.nextCheckHint(latest, 3, now, english = false))
        assertEquals("check due (4 weeks late)", HealthSchedule.nextCheckHint(latest, 3, now, english = true))
        // Just turned due → the countdown flips negative.
        val freshDue = now.minus(java.time.Duration.ofDays(93)) // 3 months + 1 day ago
        assertEquals(-1L, HealthSchedule.daysUntilCheck(freshDue, 3, now))
    }

    @Test
    fun `no schedule means no hint`() {
        assertNull(HealthSchedule.nextCheckHint(now, 0, now, english = false))
        assertNull(HealthSchedule.daysUntilCheck(now, 0, now))
    }

    @Test
    fun `dynamics between the two newest entries`() {
        val older = entry(numeric = 6.8, score = 7)
        val newer = entry(numeric = 6.3, score = 8)
        assertEquals("6,8 → 6,3 (−0,5)", HealthSchedule.dynamicsHint(newer, older, english = false))
        assertEquals("6.8 → 6.3 (−0.5)", HealthSchedule.dynamicsHint(newer, older, english = true))
        // Ratings when there is no numeric value.
        assertEquals("7 → 8 (+1)", HealthSchedule.dynamicsHint(entry(score = 8), entry(score = 7), english = false))
        // Flat values are ±0.
        assertEquals("6,3 → 6,3 (±0)", HealthSchedule.dynamicsHint(entry(numeric = 6.3), entry(numeric = 6.3), english = false))
        // Nothing to compare yet.
        assertNull(HealthSchedule.dynamicsHint(newer, null, english = false))
        assertNull(HealthSchedule.dynamicsHint(null, older, english = false))
    }

    @Test
    fun `history deltas for each row`() {
        assertEquals("(+1)", HealthSchedule.deltaHint(entry(score = 8), entry(score = 7), english = false))
        assertEquals("(−2)", HealthSchedule.deltaHint(entry(score = 6), entry(score = 8), english = false))
        assertEquals("(−0,5)", HealthSchedule.deltaHint(entry(numeric = 6.3), entry(numeric = 6.8), english = false))
        assertEquals("(+2,1)", HealthSchedule.deltaHint(entry(numeric = 81.2), entry(numeric = 79.1), english = false))
    }

    @Test
    fun `values are formatted locale-consistently`() {
        assertEquals("6,3", HealthSchedule.formatValue(6.3, english = false))
        assertEquals("6.3", HealthSchedule.formatValue(6.3, english = true))
        assertEquals("42", HealthSchedule.formatValue(42.0, english = false))
    }

    private fun entry(score: Int = 5, numeric: Double? = null): HealthEntry = HealthEntry(
        id = UUID.randomUUID(),
        metricId = "test",
        at = now,
        score = score,
        numericValue = numeric,
    )
}

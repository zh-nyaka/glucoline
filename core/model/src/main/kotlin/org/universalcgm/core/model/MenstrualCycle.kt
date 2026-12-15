package org.universalcgm.core.model

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Menstrual-cycle phase model for УК/ФЧИ (owner request 2026-11-27): insulin
 * sensitivity varies with the cycle — the luteal phase (progesterone-driven) reads
 * ~10–15 % more resistant in the literature. The factors are PRIORS, not personal
 * data: the app applies them as a visible adjustment of the estimates, never
 * silently. Length is the owner's DEFAULT 28 — with a personal average it can be
 * refined.
 */
object MenstrualCycle {
    enum class Phase(val label: String, val labelEn: String) {
        MENSTRUATION("месячные", "menstruation"),
        FOLLICULAR("фолликулярная", "follicular"),
        OVULATION("овуляция", "ovulation"),
        LUTEAL("лютеиновая", "luteal"),
    }

    const val DEFAULT_LENGTH = 28
    const val MIN_LENGTH = 21
    const val MAX_LENGTH = 40
    /** How many days the period typically lasts (owner 2026-12-15: settable). */
    const val DEFAULT_MENSTRUATION_DAYS = 5
    const val MIN_MENSTRUATION_DAYS = 1
    const val MAX_MENSTRUATION_DAYS = 10

    /** Day-of-cycle 1..length, wrapping past the length (owner 2026-12-15: personal length). */
    fun dayOfCycle(lastStart: LocalDate, today: LocalDate, length: Int = DEFAULT_LENGTH): Int {
        val d = ChronoUnit.DAYS.between(lastStart, today)
        if (d < 0) return 1
        return ((d % length) + 1).toInt()
    }

    /**
     * Phase for a day of a length-day cycle. The luteal phase is biologically fixed at
     * ~14 days; the follicular phase stretches with the total length (owner 2026-12-15).
     */
    fun phase(day: Int, length: Int = DEFAULT_LENGTH, menstruationDays: Int = DEFAULT_MENSTRUATION_DAYS): Phase {
        val lutealStart = length - 12
        val ovulationStart = (length - 14).coerceAtLeast(menstruationDays + 1)
        return when (day) {
            in 1..menstruationDays -> Phase.MENSTRUATION
            in (menstruationDays + 1)..(ovulationStart - 1) -> Phase.FOLLICULAR
            in ovulationStart..(lutealStart - 1) -> Phase.OVULATION
            else -> Phase.LUTEAL
        }
    }

    fun phaseFor(lastStart: LocalDate, today: LocalDate, length: Int = DEFAULT_LENGTH, menstruationDays: Int = DEFAULT_MENSTRUATION_DAYS): Phase =
        phase(dayOfCycle(lastStart, today, length), length, menstruationDays)

    /** ФЧИ множитель — 1.0 = без коррекции; в лютеиновую фазу чувствительность ниже. */
    fun isfFactor(day: Int, length: Int = DEFAULT_LENGTH, menstruationDays: Int = DEFAULT_MENSTRUATION_DAYS): Double =
        when (phase(day, length, menstruationDays)) {
        Phase.LUTEAL -> 0.87
        Phase.MENSTRUATION -> 0.93
        Phase.OVULATION -> 0.95
        Phase.FOLLICULAR -> 1.0
    }

    /** УК множитель — в лютеиновую фазу углеводов на 1 ЕД меньше. */
    fun carbRatioFactor(day: Int, length: Int = DEFAULT_LENGTH, menstruationDays: Int = DEFAULT_MENSTRUATION_DAYS): Double =
        when (phase(day, length, menstruationDays)) {
        Phase.LUTEAL -> 0.90
        Phase.MENSTRUATION -> 0.95
        Phase.OVULATION -> 0.95
        Phase.FOLLICULAR -> 1.0
    }
}

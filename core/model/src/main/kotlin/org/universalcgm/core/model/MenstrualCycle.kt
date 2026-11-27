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

    /** Day-of-cycle 1..N from the last period start; days before the start clamp to 1. */
    fun dayOfCycle(lastStart: LocalDate, today: LocalDate): Int {
        val d = ChronoUnit.DAYS.between(lastStart, today)
        return if (d < 0) 1 else (d + 1).toInt()
    }

    fun phase(day: Int): Phase = when (day) {
        in 1..5 -> Phase.MENSTRUATION
        in 6..13 -> Phase.FOLLICULAR
        14, 15 -> Phase.OVULATION
        else -> Phase.LUTEAL
    }

    fun phaseFor(lastStart: LocalDate, today: LocalDate): Phase = phase(dayOfCycle(lastStart, today))

    /** ФЧИ множитель — 1.0 = без коррекции; в лютеиновую фазу чувствительность ниже. */
    fun isfFactor(day: Int): Double = when (phase(day)) {
        Phase.LUTEAL -> 0.87
        Phase.MENSTRUATION -> 0.93
        Phase.OVULATION -> 0.95
        Phase.FOLLICULAR -> 1.0
    }

    /** УК множитель — в лютеиновую фазу углеводов на 1 ЕД меньше. */
    fun carbRatioFactor(day: Int): Double = when (phase(day)) {
        Phase.LUTEAL -> 0.90
        Phase.MENSTRUATION -> 0.95
        Phase.OVULATION -> 0.95
        Phase.FOLLICULAR -> 1.0
    }
}

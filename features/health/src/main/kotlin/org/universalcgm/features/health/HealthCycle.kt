package org.universalcgm.features.health

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.universalcgm.core.database.CycleStore
import org.universalcgm.core.model.MenstrualCycle
import java.time.Clock
import java.time.LocalDate

/**
 * Cycle accounting for the calculator (owner request 2026-11-27): the current day of
 * the cycle, the on/off checkbox (evening request: off = time-of-day segments only)
 * and the phase factors applied on top of the estimates.
 */
class HealthCycle(private val store: CycleStore?, private val clock: Clock) {
    private val _day = MutableStateFlow(store?.dayOfCycle(LocalDate.now(clock)))

    /** Current day-of-cycle (null = no start set); set via [setStart]. */
    val day: StateFlow<Int?> = _day.asStateFlow()

    private val _enabled = MutableStateFlow(store?.cycleEnabled() ?: true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Owner request 2026-12-15: personal cycle length (default 28). */
    private val _length = MutableStateFlow(store?.cycleLength() ?: MenstrualCycle.DEFAULT_LENGTH)
    val length: StateFlow<Int> = _length.asStateFlow()

    /** Owner request 2026-12-15: how many days the period lasts (default 5). */
    private val _periodDays = MutableStateFlow(store?.menstruationDays() ?: MenstrualCycle.DEFAULT_MENSTRUATION_DAYS)
    val periodDays: StateFlow<Int> = _periodDays.asStateFlow()

    fun setStart(date: LocalDate) {
        store?.setLastStart(date)
        _day.value = store?.dayOfCycle(LocalDate.now(clock))
    }

    fun setEnabled(enabled: Boolean) {
        store?.setCycleEnabled(enabled)
        _enabled.value = enabled
    }

    /** Owner request 2026-12-15: personal cycle length. */
    fun setLength(days: Int) {
        store?.setCycleLength(days)
        _length.value = store?.cycleLength() ?: MenstrualCycle.DEFAULT_LENGTH
        _day.value = store?.dayOfCycle(LocalDate.now(clock))
    }

    /** Owner request 2026-12-15: how many days the period lasts. */
    fun setPeriodDays(days: Int) {
        store?.setMenstruationDays(days)
        _periodDays.value = store?.menstruationDays() ?: MenstrualCycle.DEFAULT_MENSTRUATION_DAYS
    }

    /** ФЧИ множитель текущего дня цикла (1.0 when off or unset). */
    fun isfFactor(): Double = activeDay()?.let { MenstrualCycle.isfFactor(it, _length.value, _periodDays.value) } ?: 1.0

    /** УК множитель текущего дня цикла (1.0 when off or unset). */
    fun carbRatioFactor(): Double = activeDay()?.let { MenstrualCycle.carbRatioFactor(it, _length.value, _periodDays.value) } ?: 1.0

    /** The current cycle phase, or null when off/unset. */
    fun phase(): MenstrualCycle.Phase? = activeDay()?.let { MenstrualCycle.phase(it, _length.value, _periodDays.value) }

    private fun activeDay(): Int? = if (_enabled.value) _day.value else null
}

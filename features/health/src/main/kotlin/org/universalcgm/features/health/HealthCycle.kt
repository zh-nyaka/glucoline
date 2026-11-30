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

    fun setStart(date: LocalDate) {
        store?.setLastStart(date)
        _day.value = store?.dayOfCycle(LocalDate.now(clock))
    }

    fun setEnabled(enabled: Boolean) {
        store?.setCycleEnabled(enabled)
        _enabled.value = enabled
    }

    /** ФЧИ множитель текущего дня цикла (1.0 when off or unset). */
    fun isfFactor(): Double = activeDay()?.let(MenstrualCycle::isfFactor) ?: 1.0

    /** УК множитель текущего дня цикла (1.0 when off or unset). */
    fun carbRatioFactor(): Double = activeDay()?.let(MenstrualCycle::carbRatioFactor) ?: 1.0

    /** The current cycle phase, or null when off/unset. */
    fun phase(): MenstrualCycle.Phase? = activeDay()?.let(MenstrualCycle::phase)

    private fun activeDay(): Int? = if (_enabled.value) _day.value else null
}

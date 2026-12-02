package org.universalcgm.core.model

import kotlin.math.roundToInt

/**
 * The smallest dose the pen or syringe can give, U (owner 2026-12-02: «0.5 единицы невозможно
 * уколоть, у шприца шаг 1 ед»). Every advised dose is a whole number of steps.
 */
object DoseStep {
    const val DEFAULT = 1.0
    val CHOICES = listOf(0.5, 1.0)

    fun round(units: Double, step: Double = DEFAULT): Double = (units.coerceAtLeast(0.0) / step).roundToInt() * step

    /** Down to a step — for corrections, where too much is worse than too little. */
    fun floor(units: Double, step: Double = DEFAULT): Double = kotlin.math.floor(units.coerceAtLeast(0.0) / step + 1e-9) * step
}

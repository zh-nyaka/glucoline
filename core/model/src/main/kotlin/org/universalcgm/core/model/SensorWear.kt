package org.universalcgm.core.model

/**
 * Sensor wear countdown for the research CGM driver (owner request 2026-11-25: show the
 * time left under the chart). [remainingMinutes] may be negative once the sensor expired.
 */
data class SensorWear(val remainingMinutes: Long)

package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant

/**
 * «Любое значение глюкометра — истина и калибровка» (owner, 2026-12-01). The research
 * driver calibrates FORWARD from each finger-stick; the readings before it stay as the
 * sensor said them, often far off (the owner's export: 11–36 % above the meter for days).
 * This rewrites the CGM history so it passes through every meter value:
 *
 * - each meter value is an [Anchor] with two ratios, meter ÷ the CGM just BEFORE it and
 *   meter ÷ the CGM over the [AFTER_MIN] minutes AFTER it, median (≈ 1 when the driver
 *   re-calibrated on it; a median, because the first packet after a meter value may still
 *   be on the old calibration);
 * - between two anchors the factor slides linearly from the first one's «after» to the
 *   next one's «before» — the drift that piled up since a calibration is spread back
 *   over the time it built up;
 * - before the first anchor its ratio holds for [REACH_H] hours back, then 1;
 * - AFTER the last anchor nothing moves: from there on the driver's own calibration is the
 *   truth (owner report 2026-12-01: extrapolating the «after» ratio forward bent correct,
 *   freshly calibrated values — the notification was right, the dashboard was not).
 *
 * Multiplicative, clamped to [MIN_FACTOR]..[MAX_FACTOR]. Only CGM values move; meter rows
 * are the truth and stay. A view for charts and analyses — the stored rows stay as the
 * sensor reported them (the CSV export keeps the raw values).
 */
object MeterRecalibration {
    const val REACH_H = 12L
    const val NEAR_MIN = 15L
    const val AFTER_MIN = 20L
    const val MIN_FACTOR = 0.5
    const val MAX_FACTOR = 1.5

    data class Anchor(val at: Instant, val meterMgDl: Double, val before: Double, val after: Double)

    fun anchors(measurements: List<Measurement>): List<Anchor> {
        val cgm = measurements.filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }.sortedBy { it.measuredAt }
        if (cgm.isEmpty()) return emptyList()
        return measurements
            .filter { it.sourceType == MeasurementSource.MANUAL_METER && it.usableForAnalysis }
            .sortedBy { it.measuredAt }
            .mapNotNull { m ->
                val before = cgm.lastOrNull { it.measuredAt <= m.measuredAt && Duration.between(it.measuredAt, m.measuredAt).toMinutes() <= NEAR_MIN }
                val afterRatios = cgm
                    .filter { it.measuredAt > m.measuredAt && Duration.between(m.measuredAt, it.measuredAt).toMinutes() <= AFTER_MIN }
                    .map { m.valueMgDl / it.valueMgDl }.sorted()
                val after = afterRatios.takeIf { it.isNotEmpty() }?.let { it[it.size / 2].coerceIn(MIN_FACTOR, MAX_FACTOR) }
                val beforeRatio = before?.let { (m.valueMgDl / it.valueMgDl).coerceIn(MIN_FACTOR, MAX_FACTOR) }
                if (beforeRatio == null && after == null) return@mapNotNull null
                val b = beforeRatio ?: after!!
                Anchor(m.measuredAt, m.valueMgDl, before = b, after = after ?: b)
            }
    }

    /** The factor for a CGM reading at [t]. */
    fun factorAt(t: Instant, anchors: List<Anchor>): Double {
        if (anchors.isEmpty()) return 1.0
        // A reading AT a meter value belongs to the stretch before it (it is that value's «before»).
        val next = anchors.indexOfFirst { it.at >= t }
        val reach = Duration.ofHours(REACH_H)
        return when {
            next == 0 -> anchors[0].takeIf { Duration.between(t, it.at) <= reach }?.before ?: 1.0
            next == -1 -> 1.0
            else -> {
                val a = anchors[next - 1]
                val b = anchors[next]
                val span = Duration.between(a.at, b.at).toMillis().toDouble()
                val f = if (span <= 0) 1.0 else Duration.between(a.at, t).toMillis() / span
                a.after + (b.before - a.after) * f
            }
        }
    }

    /** [measurements] with every CGM value moved onto the meter values. */
    fun apply(measurements: List<Measurement>): List<Measurement> {
        val anchors = anchors(measurements)
        if (anchors.isEmpty()) return measurements
        return measurements.map { m ->
            if (m.sourceType != MeasurementSource.CGM || !m.usableForAnalysis) m
            else m.copy(valueMgDl = m.valueMgDl * factorAt(m.measuredAt, anchors))
        }
    }
}

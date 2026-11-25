package org.universalcgm.drivers.demo

import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Deterministic synthetic glucose curve for demo mode. Values are a pure function of time,
 * so the chart is stable across recompositions and restarts. A daily 40-minute "signal loss"
 * window (03:00–03:40 UTC) is left empty on purpose to demonstrate gap rendering.
 *
 * Output is labelled [MeasurementSource.DEMO] and must never be persisted or exported.
 */
class DemoGlucoseGenerator(
    val interval: Duration = Duration.ofMinutes(5),
) {
    fun valueAt(t: Instant): Double {
        val hours = t.epochSecond / 3600.0
        val hourOfDay = ((hours % 24) + 24) % 24
        var v = 105.0 + 18.0 * sin(2 * PI * (hourOfDay - 4) / 24)
        for (meal in MEALS_UTC_HOURS) {
            val dt = hourOfDay - meal
            if (dt in 0.0..4.0) v += 65.0 * dt * exp(1 - dt / 0.9) / 0.9 * 0.37
        }
        v += noise(t.epochSecond / 60) * 4.0
        return v.coerceIn(55.0, 300.0)
    }

    fun isInSignalLoss(t: Instant): Boolean {
        val minuteOfDay = Math.floorMod(t.epochSecond / 60, 1440L)
        return minuteOfDay in 180 until 220
    }

    /** Samples aligned to [interval] in `[from, to]`, skipping the synthetic signal-loss window. */
    fun series(from: Instant, to: Instant, receivedAt: Instant = to): List<Measurement> {
        if (to < from) return emptyList()
        val step = interval.seconds
        var s = Math.floorDiv(from.epochSecond + step - 1, step) * step
        val out = ArrayList<Measurement>()
        while (s <= to.epochSecond) {
            val t = Instant.ofEpochSecond(s)
            if (!isInSignalLoss(t)) out += sampleAt(t, receivedAt)
            s += step
        }
        return out
    }

    fun sampleAt(t: Instant, receivedAt: Instant): Measurement = Measurement(
        id = UUID.nameUUIDFromBytes("demo:${t.epochSecond}".toByteArray()),
        measuredAt = t,
        measuredAtOffset = ZoneOffset.UTC,
        receivedAt = receivedAt,
        valueMgDl = valueAt(t),
        sourceType = MeasurementSource.DEMO,
        sourceDriverId = DemoDriver.DRIVER_ID,
        qualityStatus = QualityStatus.UNVERIFIED,
    )

    /** Deterministic noise in [-1, 1] (SplitMix64 hash of the minute index). */
    private fun noise(minute: Long): Double {
        var z = minute + -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        z = z xor (z ushr 31)
        return (z ushr 11).toDouble() / (1L shl 53).toDouble() * 2 - 1
    }

    private companion object {
        val MEALS_UTC_HOURS = doubleArrayOf(5.0, 10.0, 16.0)
    }
}

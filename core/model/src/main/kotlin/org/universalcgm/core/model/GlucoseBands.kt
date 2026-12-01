package org.universalcgm.core.model

/**
 * Glucose-dependent coefficients (owner request 2026-11-30: «ФЧИ и УК могут меняться в
 * зависимости от текущего уровня глюкозы»). High glucose itself lowers insulin
 * sensitivity (glucotoxicity), so a unit often drops LESS at 15 mmol/L than at 8.
 *
 * Events are bucketed by their STARTING glucose into four bands; each band's factor is
 * its median over the overall median (ISF from correction tests, CR from meal analysis).
 * A band with fewer than [MIN_EVENTS] usable events keeps factor 1 — no guessing from
 * one or two points. Factors are clamped to [MIN_FACTOR]..[MAX_FACTOR].
 */
object GlucoseBands {

    /** One band of starting glucose, mg/dL: [fromMgDl] inclusive, [toMgDl] exclusive. */
    data class Band(val fromMgDl: Double, val toMgDl: Double)

    /** < 7 · 7–10 · 10–14 · ≥ 14 mmol/L. */
    val BANDS = listOf(
        Band(0.0, 126.0),
        Band(126.0, 180.0),
        Band(180.0, 252.0),
        Band(252.0, Double.POSITIVE_INFINITY),
    )

    const val MIN_EVENTS = 3
    const val MIN_FACTOR = 0.5
    const val MAX_FACTOR = 1.5

    fun indexOf(mgDl: Double): Int = BANDS.indexOfFirst { mgDl >= it.fromMgDl && mgDl < it.toMgDl }.coerceAtLeast(0)

    /** A band's data-driven factor (null = not enough events) and its usable-event count. */
    data class BandFactor(val factor: Double?, val count: Int)

    /**
     * @param items the estimator's events
     * @param start the event's starting glucose, mg/dL
     * @param value the event's coefficient (null = unusable)
     */
    fun <T> factors(items: List<T>, start: (T) -> Double, value: (T) -> Double?): List<BandFactor> {
        val usable = items.mapNotNull { e -> value(e)?.let { start(e) to it } }
        val overall = median(usable.map { it.second }) ?: return BANDS.map { BandFactor(null, 0) }
        return BANDS.indices.map { i ->
            val inBand = usable.filter { indexOf(it.first) == i }.map { it.second }
            val factor = if (inBand.size >= MIN_EVENTS) {
                median(inBand)?.let { (it / overall).coerceIn(MIN_FACTOR, MAX_FACTOR) }
            } else {
                null
            }
            BandFactor(factor, inBand.size)
        }
    }

    private fun median(values: List<Double>): Double? = values.sorted().let { it.getOrNull(it.size / 2) }
}

/**
 * The calculator's coefficients as functions of glucose: the base УК/ФЧИ (time of day,
 * cycle, or typed) times the band factor of the glucose they act at.
 */
data class GlucoseCoefficients(
    /** Base carb ratio, g/U. */
    val carbRatio: Double,
    /** Base ISF, mg/dL per unit. */
    val isfMgDl: Double,
    /** Per-band CR factors, [GlucoseBands.BANDS] order; 1 = no change. */
    val crFactors: List<Double> = List(GlucoseBands.BANDS.size) { 1.0 },
    /** Per-band ISF factors; < 1 = a unit drops less (resistance at high glucose). */
    val isfFactors: List<Double> = List(GlucoseBands.BANDS.size) { 1.0 },
) {
    fun crAt(mgDl: Double): Double = carbRatio * crFactors.getOrElse(GlucoseBands.indexOf(mgDl)) { 1.0 }

    fun isfAt(mgDl: Double): Double = isfMgDl * isfFactors.getOrElse(GlucoseBands.indexOf(mgDl)) { 1.0 }

    /**
     * Units to bring glucose from [fromMgDl] down to [toMgDl], integrating ISF band by
     * band: 16 → 7 mmol/L uses the ≥14 ISF for 16→14, the 10–14 ISF for 14→10, and so
     * on — one ISF for the whole drop would under-dose when high glucose is resistant.
     */
    fun correctionUnits(fromMgDl: Double, toMgDl: Double): Double {
        if (fromMgDl <= toMgDl) return 0.0
        var units = 0.0
        for ((i, band) in GlucoseBands.BANDS.withIndex()) {
            val hi = minOf(fromMgDl, band.toMgDl)
            val lo = maxOf(toMgDl, band.fromMgDl)
            if (hi > lo) units += (hi - lo) / (isfMgDl * isfFactors.getOrElse(i) { 1.0 })
        }
        return units
    }
}

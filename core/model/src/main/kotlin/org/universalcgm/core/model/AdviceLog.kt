package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * What the app forecast and advised, kept to check against what really happened (owner
 * request 2026-12-02: «лог рекомендаций… и смотреть насколько прогноз отличается от
 * реальности»). Two sources:
 *
 * - [Source.DASHBOARD]: the Home forecast and advice, at most every [DASHBOARD_EVERY_MIN];
 * - [Source.MEAL_PLAN]: a started dish plan — its shots, wait and the forecast WITH the
 *   plan, so the post-meal forecast is checked too (the backtest of [ForecastLearning]
 *   skips meals by design).
 */
data class AdviceLogEntry(
    val at: Instant,
    val source: Source,
    val glucoseMgDl: Double,
    /** Forecast points, minutes from [at] → mg/dL; only [AdviceLog.HORIZONS]. */
    val predicted: Map<Int, Double>,
    /** The advice as shown, short (kind + numbers). */
    val advice: String = "",
    /** The advised total, U; null when nothing was advised. */
    val units: Double? = null,
    /** Pen shots, minutes from [at] → U. */
    val shots: List<Pair<Int, Double>> = emptyList(),
    /** The meal, minutes from [at]. */
    val mealOffsetMinutes: Int? = null,
    val carbsGrams: Double? = null,
) {
    enum class Source(val id: String) {
        DASHBOARD("dashboard"),
        MEAL_PLAN("meal_plan");

        companion object {
            fun byId(id: String) = entries.firstOrNull { it.id == id }
        }
    }
}

object AdviceLog {
    val HORIZONS = listOf(30, 60, 90, 120, 180, 240)
    const val DASHBOARD_EVERY_MIN = 15L
    const val KEEP_DAYS = 90L

    /** The forecast curve's points at [HORIZONS]. */
    fun pick(curve: List<GlucosePoint>): Map<Int, Double> =
        HORIZONS.mapNotNull { h -> curve.firstOrNull { it.minute == h }?.let { h to it.mgDl } }.toMap()

    // ------------------------------------------------------------------ storage line

    /**
     * One entry as one line, tab-separated — the store's own format (the CSV export is
     * separate). Unknown or broken lines decode to null and are skipped.
     */
    fun encode(e: AdviceLogEntry): String = listOf(
        V1,
        e.at.toEpochMilli().toString(),
        e.source.id,
        e.glucoseMgDl.toString(),
        e.predicted.entries.joinToString("|") { "${it.key}:${it.value}" },
        e.advice.replace('\t', ' ').replace('\n', ' '),
        e.units?.toString().orEmpty(),
        e.shots.joinToString("|") { "${it.first}:${it.second}" },
        e.mealOffsetMinutes?.toString().orEmpty(),
        e.carbsGrams?.toString().orEmpty(),
    ).joinToString("\t")

    fun decode(line: String): AdviceLogEntry? = runCatching {
        val f = line.split('\t')
        if (f.size < 10 || f[0] != V1) return null
        fun pairs(s: String) = if (s.isEmpty()) emptyList() else s.split('|').map { p -> p.substringBefore(':') to p.substringAfter(':') }
        AdviceLogEntry(
            at = Instant.ofEpochMilli(f[1].toLong()),
            source = AdviceLogEntry.Source.byId(f[2]) ?: return null,
            glucoseMgDl = f[3].toDouble(),
            predicted = pairs(f[4]).associate { (k, v) -> k.toInt() to v.toDouble() },
            advice = f[5],
            units = f[6].toDoubleOrNull(),
            shots = pairs(f[7]).map { (k, v) -> k.toInt() to v.toDouble() },
            mealOffsetMinutes = f[8].toIntOrNull(),
            carbsGrams = f[9].toDoubleOrNull(),
        )
    }.getOrNull()

    private const val V1 = "v1"
}

/**
 * The logged forecasts against the CGM that followed (meter-recalibrated): per source and
 * horizon, how far off and which way. bias = actual − forecast: > 0 means reality ran
 * HIGHER than forecast — the advice under-dosed.
 */
object ForecastAudit {
    data class Row(
        val source: AdviceLogEntry.Source,
        val horizonMin: Int,
        val count: Int,
        val maeMgDl: Double,
        val biasMgDl: Double,
    )

    /** One forecast point next to what happened. */
    data class Point(val entry: AdviceLogEntry, val horizonMin: Int, val predictedMgDl: Double, val actualMgDl: Double?)

    fun points(entries: List<AdviceLogEntry>, cgm: List<Measurement>): List<Point> {
        val sorted = MeterRecalibration.apply(cgm)
            .filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }
            .sortedBy { it.measuredAt }
        return entries.flatMap { e ->
            e.predicted.toSortedMap().map { (h, p) ->
                Point(e, h, p, CgmSampling.valueAt(sorted, e.at.plus(Duration.ofMinutes(h.toLong())), 5, 20))
            }
        }
    }

    fun evaluate(entries: List<AdviceLogEntry>, cgm: List<Measurement>): List<Row> =
        points(entries, cgm).filter { it.actualMgDl != null }
            .groupBy { it.entry.source to it.horizonMin }
            .map { (key, pts) ->
                val errors = pts.map { it.actualMgDl!! - it.predictedMgDl }
                Row(key.first, key.second, errors.size, errors.map(::abs).average(), errors.average())
            }
            .sortedWith(compareBy({ it.source.ordinal }, { it.horizonMin }))
}

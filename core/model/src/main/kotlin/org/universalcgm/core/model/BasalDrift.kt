package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Is the basal right — judged from ORDINARY days, no planned fast (owner request
 * 2026-12-01: «выделить влияние инсулинов… что доза базала некорректна»).
 *
 * The idea of the basal test ([BasalRateTest]), applied to whatever quiet stretches the
 * records already contain: a moment is **quiet** when
 *
 * - no bolus is still acting (rapid/short IOB ≤ [MAX_BOLUS_IOB_U], dm61 curves);
 * - no meal is still absorbing — its speed class's duration, +5 h when it has protein/fat
 *   (TD1 FPU), + [MEAL_TAIL_MIN];
 * - no workout within its span + [WORKOUT_TAIL_MIN] (raised sensitivity);
 * - not within [AFTER_LOW_MIN] after a low (unlogged rescue carbs, rebound);
 * - the CGM has a reading there;
 * - the diary is KEPT around it: some dose or meal within [LOGGED_WINDOW_H] h before the
 *   stretch or during it (owner's export 2026-12-01 — the app can't tell «didn't eat»
 *   from «didn't record», and an unlogged snack must not read as a weak basal).
 *
 * Then glucose should stay flat; any slope is the basal (plus the liver) being off.
 * Quiet stretches are clipped to the [TimeOfDaySegments] blocks; each piece of at least
 * [MIN_PIECE_MIN] gives one least-squares slope, mg/dL per hour. A low reached inside a
 * quiet stretch counts as direct evidence of too much basal.
 *
 * Per block: the median slope over ≥ [MIN_DAYS] distinct days, and how many pieces agree
 * with its sign. A dose suggestion is offered only when the blocks don't contradict each
 * other: the median deficit `slope / ISF × 24 h`, capped at ±[MAX_CHANGE_SHARE] of the
 * daily basal, in 0.5 U steps. Data from before the last basal change (+ [SETTLE_DAYS]
 * to settle) is ignored. Educational estimate, not medical advice.
 */
object BasalDrift {

    data class Piece(
        val date: LocalDate,
        val start: Instant,
        val end: Instant,
        /** Least-squares slope, mg/dL per hour. */
        val slopeMgDlPerHour: Double,
        /** The piece ended in a low (< [LOW_MG_DL]). */
        val endedLow: Boolean,
    ) {
        val minutes: Long get() = Duration.between(start, end).toMinutes()
    }

    enum class Verdict { NOT_ENOUGH_DATA, OK, TOO_WEAK, TOO_STRONG, MIXED }

    data class Block(
        val segment: TimeOfDaySegments.Segment,
        val pieces: List<Piece>,
        val days: Int,
        /** Median slope, mg/dL/h; null without pieces. */
        val medianSlopeMgDlPerHour: Double?,
        /** Share of pieces on the median's side of zero, 0..1. */
        val agreement: Double,
        /** Distinct days with a low inside a quiet stretch. */
        val lowDays: Int,
        val verdict: Verdict,
    )

    sealed interface Suggestion {
        /** Change the daily long-acting dose by [deltaUnits] (0.5 U steps). */
        data class Change(val deltaUnits: Double, val currentDailyUnits: Double) : Suggestion
        /** Direction known, size not (no ISF or no recorded basal): ±5–10 %. */
        data class Direction(val increase: Boolean) : Suggestion
        /** One block too weak while another too strong: the shape, not the amount, is off. */
        data object Uneven : Suggestion
        data object Fine : Suggestion
        data object NotEnoughData : Suggestion
    }

    data class Result(
        val blocks: List<Block>,
        /** Pieces before this moment were not used (last basal change + settling). */
        val usedFrom: Instant,
        val zone: ZoneId,
        /** Quiet stretches dropped because nothing was recorded around them. */
        val unloggedPieces: Int = 0,
    ) {
        /**
         * The drift the other models should add on top of insulin and food: a block's
         * median where its verdict is settled (OK / too weak / too strong), 0 where it is
         * not (too little data, inconsistent) — an unproven drift must not bend them.
         */
        fun rate(): BasalDriftRate {
            val bySegment = blocks.associate { b ->
                b.segment to when (b.verdict) {
                    Verdict.OK, Verdict.TOO_WEAK -> b.medianSlopeMgDlPerHour ?: 0.0
                    // Lows prove "too strong" even when the median slope is not negative.
                    Verdict.TOO_STRONG -> minOf(b.medianSlopeMgDlPerHour ?: 0.0, 0.0)
                    Verdict.MIXED, Verdict.NOT_ENOUGH_DATA -> 0.0
                }
            }
            if (bySegment.values.all { it == 0.0 }) return BasalDriftRate.NONE
            return BasalDriftRate { at -> bySegment[segmentOf(at, zone)] ?: 0.0 }
        }
    }

    const val MAX_BOLUS_IOB_U = 0.3
    const val MEAL_TAIL_MIN = 60L
    const val FAT_PROTEIN_TAIL_MIN = 300L
    const val WORKOUT_TAIL_MIN = 360L
    const val AFTER_LOW_MIN = 180L
    const val LOW_MG_DL = 70.0
    const val MIN_PIECE_MIN = 120L
    const val MIN_LOW_PIECE_MIN = 30L
    const val MIN_DAYS = 3
    const val DRIFT_MG_DL_PER_HOUR = 5.0
    const val MIN_AGREEMENT = 0.7
    const val MIN_LOW_DAYS = 2
    const val MAX_CHANGE_SHARE = 0.10
    const val SETTLE_DAYS = 2L
    const val LOGGED_WINDOW_H = 24L
    const val BASAL_CHANGE_SHARE = 0.10
    private const val STEP_MIN = 5L

    fun analyze(
        cgm: List<Measurement>,
        meals: List<CarbMeal>,
        doses: List<InsulinDose>,
        workouts: List<Workout>,
        zone: ZoneId,
        now: Instant,
        lookBackDays: Long = 14,
    ): Result {
        val usedFrom = maxOf(now.minus(Duration.ofDays(lookBackDays)), lastBasalChange(doses, zone, now) ?: Instant.MIN)
        val points = cgm
            .filter {
                it.sourceType == MeasurementSource.CGM && it.usableForAnalysis &&
                    it.measuredAt >= usedFrom && it.measuredAt <= now
            }
            .sortedBy { it.measuredAt }
        val quiet = if (points.isEmpty()) emptyList() else quietPieces(points, meals, doses, workouts, zone, usedFrom, now)
        val records = (doses.map { it.injectedAt } + meals.map { it.eatenAt }).sorted()
        val pieces = quiet.filter { p ->
            val from = p.start.minus(Duration.ofHours(LOGGED_WINDOW_H))
            records.any { it >= from && it <= p.end }
        }
        val blocks = TimeOfDaySegments.SEGMENTS.map { seg -> block(seg, pieces.filter { inSegment(it.start, seg, zone) }) }
        return Result(blocks, usedFrom, zone, unloggedPieces = quiet.size - pieces.size)
    }

    /** Mean daily long/intermediate units over the last 7 recorded days; null with < 3 days. */
    fun dailyBasalUnits(doses: List<InsulinDose>, zone: ZoneId, now: Instant): Double? {
        val totals = basalByDay(doses, zone, now).entries.sortedByDescending { it.key }.take(7).map { it.value }
        return if (totals.size >= 3) totals.average() else null
    }

    // ------------------------------------------------------------------ quiet stretches

    private fun quietPieces(
        points: List<Measurement>,
        meals: List<CarbMeal>,
        doses: List<InsulinDose>,
        workouts: List<Workout>,
        zone: ZoneId,
        from: Instant,
        now: Instant,
    ): List<Piece> {
        val boluses = doses.mapNotNull { d ->
            InsulinCatalog.byId(d.profileId)
                ?.takeIf { it.kind.bolus && d.injectedAt.plus(Duration.ofMinutes((it.delayMinutes + it.durationMinutes).toLong())) > from }
                ?.let { d to it }
        }
        val mealBusy = meals.map { m ->
            val tail = m.kind.durationMinutes + MEAL_TAIL_MIN + if (m.hiddenCarbsGrams() > 0) FAT_PROTEIN_TAIL_MIN else 0
            m.eatenAt to m.eatenAt.plus(Duration.ofMinutes(tail))
        }
        val workoutBusy = workouts.map { it.at to it.at.plus(Duration.ofMinutes(it.durationMinutes + WORKOUT_TAIL_MIN)) }
        val lows = points.filter { it.valueMgDl < LOW_MG_DL }.map { it.measuredAt }

        fun busy(t: Instant): Boolean =
            mealBusy.any { (a, b) -> t >= a && t < b } ||
                workoutBusy.any { (a, b) -> t >= a && t < b } ||
                lows.any { t > it && t < it.plus(Duration.ofMinutes(AFTER_LOW_MIN)) } ||
                boluses.sumOf { (d, p) ->
                    val min = Duration.between(d.injectedAt, t).toMinutes().toDouble()
                    if (min < 0) 0.0 else InsulinAction.unitsOnBoard(p, min, d.units)
                } > MAX_BOLUS_IOB_U

        val pieces = mutableListOf<Piece>()
        var run = mutableListOf<Pair<Instant, Double>>()
        fun flush(endedLow: Boolean) {
            if (run.isNotEmpty()) pieces += split(run, zone, endedLow)
            run = mutableListOf()
        }
        var t = from
        while (t <= now) {
            val g = CgmSampling.valueAt(points, t, toleranceMinutes = 10, maxGapMinutes = 20)
            when {
                g == null || busy(t) -> flush(false)
                g < LOW_MG_DL -> { run += t to g; flush(true) }
                else -> run += t to g
            }
            t = t.plus(Duration.ofMinutes(STEP_MIN))
        }
        flush(false)
        return pieces
    }

    /** A quiet run cut at the segment borders; pieces shorter than [MIN_PIECE_MIN] dropped (a low: [MIN_LOW_PIECE_MIN]). */
    private fun split(run: List<Pair<Instant, Double>>, zone: ZoneId, endedLow: Boolean): List<Piece> {
        val parts = run.groupByConsecutive { segmentOf(it.first, zone) }
        return parts.mapIndexedNotNull { i, part ->
            val low = endedLow && i == parts.lastIndex
            val minutes = Duration.between(part.first().first, part.last().first).toMinutes()
            if (minutes < if (low) MIN_LOW_PIECE_MIN else MIN_PIECE_MIN) return@mapIndexedNotNull null
            Piece(
                date = part.first().first.atZone(zone).toLocalDate(),
                start = part.first().first,
                end = part.last().first,
                slopeMgDlPerHour = slopePerHour(part),
                endedLow = low,
            )
        }
    }

    private fun <T, K> List<T>.groupByConsecutive(key: (T) -> K): List<List<T>> {
        val out = mutableListOf<MutableList<T>>()
        var lastKey: Any? = Any()
        for (item in this) {
            val k = key(item)
            if (out.isEmpty() || k != lastKey) out += mutableListOf(item) else out.last() += item
            lastKey = k
        }
        return out
    }

    private fun slopePerHour(part: List<Pair<Instant, Double>>): Double {
        val t0 = part.first().first
        val xs = part.map { Duration.between(t0, it.first).toMinutes() / 60.0 }
        val ys = part.map { it.second }
        val mx = xs.average()
        val my = ys.average()
        val den = xs.sumOf { (it - mx) * (it - mx) }
        return if (den == 0.0) 0.0 else xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / den
    }

    private fun segmentOf(t: Instant, zone: ZoneId): TimeOfDaySegments.Segment =
        TimeOfDaySegments.SEGMENTS.first { inSegment(t, it, zone) }

    private fun inSegment(t: Instant, seg: TimeOfDaySegments.Segment, zone: ZoneId): Boolean =
        t.atZone(zone).hour.let { it >= seg.startHour && it < seg.endHour }

    // ------------------------------------------------------------------ verdicts

    private fun block(seg: TimeOfDaySegments.Segment, pieces: List<Piece>): Block {
        val days = pieces.map { it.date }.distinct().size
        val lowDays = pieces.filter { it.endedLow }.map { it.date }.distinct().size
        val slopes = pieces.map { it.slopeMgDlPerHour }.sorted()
        val median = slopes.takeIf { it.isNotEmpty() }?.let { s ->
            if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        }
        val agreement = median?.let { m -> slopes.count { (it >= 0) == (m >= 0) }.toDouble() / slopes.size } ?: 0.0
        val verdict = when {
            lowDays >= MIN_LOW_DAYS -> Verdict.TOO_STRONG
            days < MIN_DAYS || median == null -> Verdict.NOT_ENOUGH_DATA
            abs(median) < DRIFT_MG_DL_PER_HOUR -> Verdict.OK
            agreement < MIN_AGREEMENT -> Verdict.MIXED
            median > 0 -> Verdict.TOO_WEAK
            else -> Verdict.TOO_STRONG
        }
        return Block(seg, pieces, days, median, agreement, lowDays, verdict)
    }

    /** The dose suggestion for [result]; [isfMgDl] sizes it (null = direction only). */
    fun suggest(result: Result, doses: List<InsulinDose>, isfMgDl: Double?, now: Instant, doseStep: Double = DoseStep.DEFAULT): Suggestion {
        val blocks = result.blocks
        val zone = result.zone
        val weak = blocks.any { it.verdict == Verdict.TOO_WEAK }
        val strong = blocks.any { it.verdict == Verdict.TOO_STRONG }
        return when {
            weak && strong -> Suggestion.Uneven
            !weak && !strong ->
                if (blocks.any { it.verdict == Verdict.OK }) Suggestion.Fine else Suggestion.NotEnoughData
            else -> {
                val daily = dailyBasalUnits(doses, zone, now)
                val usable = blocks.filter { it.verdict != Verdict.NOT_ENOUGH_DATA }.flatMap { it.pieces }
                    .map { it.slopeMgDlPerHour }.sorted()
                val median = usable[usable.size / 2]
                if (daily == null || isfMgDl == null || isfMgDl <= 0) return Suggestion.Direction(increase = weak)
                val cap = daily * MAX_CHANGE_SHARE
                val raw = (median / isfMgDl * 24.0).coerceIn(-cap, cap)
                // Never "0 U" when a block says it's off: at least one pen step.
                val steps = (abs(raw) / doseStep).roundToInt().coerceAtLeast(1)
                Suggestion.Change(deltaUnits = steps * doseStep * if (weak) 1 else -1, currentDailyUnits = daily)
            }
        }
    }

    // ------------------------------------------------------------------ basal history

    private fun basalByDay(doses: List<InsulinDose>, zone: ZoneId, now: Instant): Map<LocalDate, Double> =
        doses.filter { d -> d.injectedAt <= now && InsulinCatalog.byId(d.profileId)?.kind?.bolus == false }
            .groupBy { it.injectedAt.atZone(zone).toLocalDate() }
            .mapValues { (_, ds) -> ds.sumOf { it.units } }

    /**
     * Start of the period on the current basal dose, + [SETTLE_DAYS]: walking back from the
     * newest recorded day, the first day whose total differs from it by more than
     * [BASAL_CHANGE_SHARE] marks the change. Null when the dose never changed.
     */
    private fun lastBasalChange(doses: List<InsulinDose>, zone: ZoneId, now: Instant): Instant? {
        val days = basalByDay(doses, zone, now).entries.sortedByDescending { it.key }
        val latest = days.firstOrNull()?.value ?: return null
        val changed = days.firstOrNull { abs(it.value - latest) > latest * BASAL_CHANGE_SHARE } ?: return null
        return changed.key.plusDays(1 + SETTLE_DAYS).atStartOfDay(zone).toInstant()
    }
}

/**
 * The basal's error as a glucose drift (owner request 2026-12-01: «выделить влияние
 * инсулинов»): what glucose does on its own between insulin and food. [NONE] keeps the
 * old assumption that the basal holds glucose flat.
 */
fun interface BasalDriftRate {
    /** mg/dL per hour at [at]. */
    fun mgDlPerHourAt(at: Instant): Double

    /** Glucose the basal error adds from [from] to [to], mg/dL (negative when [to] < [from]). */
    fun accumulated(from: Instant, to: Instant): Double {
        if (this === NONE || from == to) return 0.0
        if (to < from) return -accumulated(to, from)
        var sum = 0.0
        var t = from
        while (t < to) {
            val next = minOf(t.plus(Duration.ofMinutes(5)), to)
            val hours = Duration.between(t, next).toMillis() / 3_600_000.0
            sum += mgDlPerHourAt(t.plusMillis(Duration.between(t, next).toMillis() / 2)) * hours
            t = next
        }
        return sum
    }

    companion object {
        val NONE: BasalDriftRate = BasalDriftRate { 0.0 }
    }
}

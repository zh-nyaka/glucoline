package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The forecast checks itself against what really happened and corrects its own effect
 * sizes (owner request 2026-12-01: «чтоб он точность своих прогнозов корректировал»).
 *
 * **Backtest.** Every [STEP_MIN] over the last [LOOK_BACK_DAYS] days the forecast is run
 * from the recorded state — glucose, trend, boluses on board, meals absorbing, the basal
 * drift — and compared with the CGM [HORIZONS] later. Only «clean» windows count: nothing
 * new injected or eaten inside the horizon (an unforeseeable meal is not the model's
 * error). The CGM is the meter-recalibrated one ([MeterRecalibration]).
 *
 * **Learning.** The miss at [FIT_HORIZON_MIN] is regressed on what the forecast attributed
 * to insulin and to each carb speed class:
 * `actual − forecast ≈ −(α − 1)·insulin + Σ (β_k − 1)·carbs_k` (ridge, shrunk towards «no
 * change»). α scales insulin's effect, β_k each class's (the owner's data: legumes and
 * peas rose far less than their label — slow carbs overestimated).
 *
 * **Safety.** A factor only moves with [MIN_SAMPLES] windows behind it. Towards LESS insulin
 * (insulin stronger, carbs weaker) it may go to [INSULIN_MAX] / [CARB_MIN]. Towards MORE
 * insulin it needs twice the windows and stops at [INSULIN_MIN] / [CARB_MAX] — narrower on
 * purpose. Windows that missed by more than [OUTLIER_MG_DL] are left out of the fit: on the
 * owner's data one probable typo (10 U at night that moved nothing) once pulled the whole
 * fit, and an unlogged snack looks the same. The first version applied only the «less»
 * side; that left the forecast blind to post-meal rises (audit 2026-12-02: peaks of
 * 13–16 mmol/L the advice kept under-dosing).
 */
object ForecastLearning {
    const val LOOK_BACK_DAYS = 14L
    const val STEP_MIN = 30L
    val HORIZONS = listOf(60, 120)
    const val FIT_HORIZON_MIN = 120
    const val MIN_SAMPLES = 8
    /** Corrections smaller than this are noise (trend momentum, sensor jitter): kept at 1. */
    const val DEADBAND = 0.1
    /** A window «has» insulin / a carb class when the forecast gives it at least this much, mg/dL. */
    const val MIN_EFFECT_MG_DL = 10.0
    private const val RIDGE = 0.3
    const val INSULIN_MAX = 1.6
    const val CARB_MIN = 0.5
    /** The «more insulin» side, applied only with [MIN_SAMPLES] × 2 windows. */
    const val INSULIN_MIN = 0.8
    const val CARB_MAX = 1.3
    /** A miss this large is an unlogged meal or a typo, not the model: left out of the fit. */
    const val OUTLIER_MG_DL = 90.0
    /** Bounds for [Result.observed] — what the data says, shown, not applied. */
    const val OBSERVED_MIN = 0.5
    const val OBSERVED_MAX = 1.6

    /** Effect-size corrections; 1 = as the coefficients say. */
    data class Factors(
        /** × insulin's glucose-lowering effect (> 1 = insulin works stronger than ФЧИ says). */
        val insulin: Double = 1.0,
        /** × each carb class's rise. */
        val carbs: Map<CarbKind, Double> = emptyMap(),
        /**
         * × each insulin's TIME scale by [InsulinProfile.id] (owner request 2026-12-01: «как
         * инсулин действует именно у меня»): peak and duration both × f; < 1 = faster.
         */
        val insulinSpeed: Map<String, Double> = emptyMap(),
        /** × each carb class's time scale: < 1 = absorbed faster than the generic curve. */
        val carbSpeed: Map<CarbKind, Double> = emptyMap(),
    ) {
        fun carb(kind: CarbKind): Double = carbs[kind] ?: 1.0

        val isIdentity: Boolean
            get() = insulin == 1.0 && carbs.values.all { it == 1.0 } &&
                insulinSpeed.values.all { it == 1.0 } && carbSpeed.values.all { it == 1.0 }

        val hasTiming: Boolean get() = insulinSpeed.values.any { it != 1.0 } || carbSpeed.values.any { it != 1.0 }

        /**
         * [p] on the personal time scale. The dm61 curve is scale-invariant — peak and
         * duration × f is exactly the same curve stretched by f — so one factor says it all.
         */
        fun profile(p: InsulinProfile): InsulinProfile {
            val f = insulinSpeed[p.id]?.takeIf { it != 1.0 } ?: return p
            return p.copy(peakMinutes = (p.peakMinutes * f).roundToInt(), durationMinutes = (p.durationMinutes * f).roundToInt())
        }

        fun events(events: List<InsulinEvent>): List<InsulinEvent> =
            if (insulinSpeed.isEmpty()) events else events.map { it.copy(profile = profile(it.profile)) }

        /** The generic curve of [kind] on the personal time scale. */
        fun carbCurve(kind: CarbKind): CarbCurve {
            val base = CarbCurve.of(kind)
            val f = carbSpeed[kind]?.takeIf { it != 1.0 } ?: return base
            return CarbCurve { m -> base.absorbedFraction(m / f) }
        }

        /** The class's absorption peak on the personal time scale, minutes. */
        fun carbPeakMinutes(kind: CarbKind): Int = (kind.peakMinutes * (carbSpeed[kind] ?: 1.0)).roundToInt()

        /**
         * The coefficients with [insulin] applied: ISF and CR both × α, so a unit drops more
         * while a gram still raises the same (carb sensitivity = ISF ÷ CR is unchanged).
         */
        fun applyTo(c: GlucoseCoefficients): GlucoseCoefficients =
            if (insulin == 1.0) c else c.copy(isfMgDl = c.isfMgDl * insulin, carbRatio = c.carbRatio * insulin)
    }

    data class Accuracy(val horizonMin: Int, val windows: Int, val maeMgDl: Double, val biasMgDl: Double)

    data class Result(
        /** Applied: towards less insulin freely, towards more within the narrower bounds. */
        val factors: Factors,
        /** What the data says either way (bounded), for display — includes «more insulin» findings. */
        val observed: Factors,
        /** The forecast as it is. */
        val before: List<Accuracy>,
        /** With [factors] — on the same windows, so somewhat optimistic. */
        val after: List<Accuracy>,
        /** Windows with each effect present: insulin, then each carb class. */
        val insulinWindows: Int,
        val carbWindows: Map<CarbKind, Int>,
    )

    private class Window(
        val at: Instant,
        val glucose: Double,
        val trend: Double,
        val insulin: List<InsulinEvent>,
        val carbs: List<Pair<CarbKind, CarbEvent>>,
        val actual: Map<Int, Double>,
        /** Protein/fat tails (generic curve offsets; the slow class's factor and timing apply). */
        val tails: List<CarbEvent> = emptyList(),
    )

    fun learn(
        cgm: List<Measurement>,
        meals: List<CarbMeal>,
        doses: List<InsulinDose>,
        coefficients: GlucoseCoefficients,
        drift: BasalDriftRate,
        now: Instant,
    ): Result {
        val sorted = MeterRecalibration.apply(cgm).filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }.sortedBy { it.measuredAt }
        val windows = windows(sorted, meals, doses, now)
        // First WHEN things act (time scales), then HOW MUCH (effect sizes) on that timing.
        val timing = learnTiming(windows, coefficients, drift)
        // Regressors at the fit horizon: −insulin, then carbs by class; the target is the miss.
        val kinds = CarbKind.entries
        val rows = windows.mapNotNull { w ->
            val actual = w.actual[FIT_HORIZON_MIN] ?: return@mapNotNull null
            val forecast = predict(w, coefficients, timing, drift, FIT_HORIZON_MIN)
            val isf = coefficients.isfAt(w.glucose)
            val csf = isf / coefficients.crAt(w.glucose)
            val ins = timing.events(w.insulin).sumOf { absorbed(it, FIT_HORIZON_MIN) } * isf
            val carbs = kinds.map { k ->
                val tails = if (k == CarbKind.SLOW) w.tails.sumOf { grams(tail(it, timing), FIT_HORIZON_MIN) } else 0.0
                (w.carbs.filter { it.first == k }.sumOf { (_, e) -> grams(e.copy(curve = timing.carbCurve(k)), FIT_HORIZON_MIN) } + tails) * csf
            }
            Pair(doubleArrayOf(-ins) + carbs.toDoubleArray(), actual - forecast)
        }.filter { abs(it.second) <= OUTLIER_MG_DL }
        val present = (0..kinds.size).map { j -> rows.count { abs(it.first[j]) >= MIN_EFFECT_MG_DL } }
        val w = ridge(rows.map { it.first }, rows.map { it.second })
        fun factor(j: Int) =
            if (present[j] < MIN_SAMPLES || abs(w[j]) < DEADBAND) 1.0 else (1 + w[j]).coerceIn(OBSERVED_MIN, OBSERVED_MAX)
        val observed = timing.copy(
            insulin = factor(0),
            carbs = kinds.withIndex().associate { (i, k) -> k to factor(i + 1) },
        )
        // «More insulin» (insulin weaker, carbs stronger) needs twice the evidence.
        fun moreAllowed(j: Int) = present[j] >= 2 * MIN_SAMPLES
        val factors = timing.copy(
            insulin = observed.insulin.coerceIn(if (moreAllowed(0)) INSULIN_MIN else 1.0, INSULIN_MAX),
            carbs = kinds.withIndex().associate { (i, k) ->
                k to observed.carb(k).coerceIn(CARB_MIN, if (moreAllowed(i + 1)) CARB_MAX else 1.0)
            },
        )
        val before = accuracy(windows, coefficients, Factors(), drift)
        val withEffects = accuracy(windows, coefficients, factors, drift)
        // An effect size is kept only when it really makes the forecast miss less — the ridge
        // fit alone once applied «insulin ×0.82» that made it slightly worse (audit 2026-12-02).
        val timingOnly = accuracy(windows, coefficients, timing, drift)
        val applied = if (withEffects.sumOf { it.maeMgDl } < timingOnly.sumOf { it.maeMgDl }) factors else timing
        return Result(
            factors = applied,
            observed = observed,
            before = before,
            after = if (applied === factors) withEffects else timingOnly,
            insulinWindows = present[0],
            carbWindows = kinds.withIndex().associate { (i, k) -> k to present[i + 1] },
        )
    }

    // ------------------------------------------------------------------ backtest

    private fun windows(sorted: List<Measurement>, meals: List<CarbMeal>, doses: List<InsulinDose>, now: Instant): List<Window> {
        if (sorted.isEmpty()) return emptyList()
        val maxH = HORIZONS.max().toLong()
        val start = maxOf(sorted.first().measuredAt.plus(Duration.ofHours(6)), now.minus(Duration.ofDays(LOOK_BACK_DAYS)))
        val out = mutableListOf<Window>()
        var t = start
        while (t <= now.minus(Duration.ofMinutes(maxH))) {
            val end = t.plus(Duration.ofMinutes(maxH))
            val clean = doses.none { it.injectedAt > t && it.injectedAt <= end } && meals.none { it.eatenAt > t && it.eatenAt <= end }
            val g = CgmSampling.valueAt(sorted, t, 5, 20)
            val past = CgmSampling.valueAt(sorted, t.minus(Duration.ofMinutes(10)), 5, 20)
            if (clean && g != null && past != null) {
                val insulin = doses.mapNotNull { d ->
                    val p = InsulinCatalog.byId(d.profileId)?.takeIf { it.kind.bolus } ?: return@mapNotNull null
                    val m = Duration.between(d.injectedAt, t).toMinutes()
                    if (m in 0..(p.delayMinutes + p.durationMinutes).toLong()) InsulinEvent(-m.toDouble(), d.units, p) else null
                }
                val carbs = meals.mapNotNull { m ->
                    val min = Duration.between(m.eatenAt, t).toMinutes()
                    if (min < 0 || min > RecentCarbs.HOURS * 60) null else m.kind to CarbEvent(-min.toDouble(), m.carbsGrams, CarbCurve.of(m.kind))
                }
                val tails = meals.mapNotNull { m ->
                    val min = Duration.between(m.eatenAt, t).toMinutes()
                    if (min < 0 || min > RecentCarbs.HOURS * 60) null else RecentCarbs.fatProteinTail(m, -min.toDouble())
                }
                val actual = HORIZONS.mapNotNull { h -> CgmSampling.valueAt(sorted, t.plus(Duration.ofMinutes(h.toLong())), 5, 20)?.let { h to it } }.toMap()
                if (actual.isNotEmpty()) out += Window(t, g, (g - past) / 10.0, insulin, carbs, actual, tails)
            }
            t = t.plus(Duration.ofMinutes(STEP_MIN))
        }
        return out
    }

    private fun predict(w: Window, c: GlucoseCoefficients, f: Factors, drift: BasalDriftRate, horizon: Int): Double =
        curve(w, c, f, drift, horizon).last().mgDl

    private fun curve(w: Window, c: GlucoseCoefficients, f: Factors, drift: BasalDriftRate, horizon: Int): List<GlucosePoint> =
        GlucosePredictor.predict(
            w.glucose, w.trend, f.events(w.insulin),
            w.carbs.map { (k, e) -> e.copy(grams = e.grams * f.carb(k), curve = f.carbCurve(k)) } + w.tails.map { tail(it, f) },
            f.applyTo(c), horizon, drift, w.at,
        )

    /** A protein/fat tail with the slow class's learned strength and timing. */
    private fun tail(e: CarbEvent, f: Factors): CarbEvent =
        e.copy(grams = e.grams * f.carb(CarbKind.SLOW), curve = MealMix.fatProteinCurve(f.carbCurve(CarbKind.SLOW)))

    // ------------------------------------------------------------------ timing

    /** Time-scale candidates: 25 % faster … 40 % slower than the reference curve. */
    private val SPEEDS = listOf(0.75, 0.85, 1.0, 1.15, 1.3, 1.4)
    /** A curve needs this many windows where it acts noticeably before its timing moves. */
    const val MIN_TIMING_WINDOWS = 15
    /** …and the forecast must miss at least this much less with it: a share and mg/dL. */
    const val MIN_TIMING_GAIN = 0.05
    const val MIN_TIMING_GAIN_MG_DL = 2.0
    private const val ACTIVE_UNITS = 0.5
    private const val ACTIVE_GRAMS = 5.0

    /**
     * The personal time scales (owner request 2026-12-01): for each insulin and carb class
     * that acts in enough windows, the speed from [SPEEDS] with the smallest forecast miss
     * (60 and 120 min together), one curve at a time, two passes. A speed is kept only when
     * it beats the current one by [MIN_TIMING_GAIN] and [MIN_TIMING_GAIN_MG_DL] — timing is
     * hard to see in noisy data.
     */
    private fun learnTiming(windows: List<Window>, c: GlucoseCoefficients, drift: BasalDriftRate): Factors {
        if (windows.isEmpty()) return Factors()
        fun cost(f: Factors): Double {
            var sum = 0.0
            var n = 0
            for (w in windows) {
                val points = curve(w, c, f, drift, HORIZONS.max())
                for (h in HORIZONS) {
                    val actual = w.actual[h] ?: continue
                    sum += abs(points.first { it.minute == h }.mgDl - actual)
                    n++
                }
            }
            return if (n == 0) 0.0 else sum / n
        }
        val insulinIds = windows.flatMap { w -> w.insulin.filter { absorbed(it, FIT_HORIZON_MIN) >= ACTIVE_UNITS }.map { it.profile.id }.distinct() }
            .groupingBy { it }.eachCount().filterValues { it >= MIN_TIMING_WINDOWS }.keys
        val kinds = CarbKind.entries.filter { k ->
            windows.count { w -> w.carbs.any { (kind, e) -> kind == k && grams(e, FIT_HORIZON_MIN) >= ACTIVE_GRAMS } } >= MIN_TIMING_WINDOWS
        }
        var best = Factors()
        var bestCost = cost(best)
        repeat(2) {
            for (id in insulinIds) {
                for (s in SPEEDS) {
                    val f = best.copy(insulinSpeed = best.insulinSpeed + (id to s))
                    val cst = cost(f)
                    if (bestCost - cst >= maxOf(bestCost * MIN_TIMING_GAIN, MIN_TIMING_GAIN_MG_DL)) { best = f; bestCost = cst }
                }
            }
            for (k in kinds) {
                for (s in SPEEDS) {
                    val f = best.copy(carbSpeed = best.carbSpeed + (k to s))
                    val cst = cost(f)
                    if (bestCost - cst >= maxOf(bestCost * MIN_TIMING_GAIN, MIN_TIMING_GAIN_MG_DL)) { best = f; bestCost = cst }
                }
            }
        }
        return best
    }

    private fun accuracy(windows: List<Window>, c: GlucoseCoefficients, f: Factors, drift: BasalDriftRate): List<Accuracy> =
        HORIZONS.map { h ->
            val errors = windows.mapNotNull { w -> w.actual[h]?.let { predict(w, c, f, drift, h) - it } }
            Accuracy(h, errors.size, errors.map { abs(it) }.average().takeIf { errors.isNotEmpty() } ?: 0.0, errors.average().takeIf { errors.isNotEmpty() } ?: 0.0)
        }

    /** Units of [e] absorbed within [horizon] minutes from now. */
    private fun absorbed(e: InsulinEvent, horizon: Int): Double {
        val a = maxOf(0.0, -e.offsetMinutes)
        return e.units * (InsulinAction.iobRemaining(e.profile, a) - InsulinAction.iobRemaining(e.profile, a + horizon))
    }

    private fun grams(e: CarbEvent, horizon: Int): Double {
        val a = maxOf(0.0, -e.offsetMinutes)
        return e.grams * (e.curve.absorbedFraction(a + horizon) - e.curve.absorbedFraction(a))
    }

    /**
     * Ridge least squares: (XᵀX + λ·diag(XᵀX) + ε·I) w = Xᵀy. The diagonal penalty shrinks
     * every weight towards 0 (= factor 1) in proportion to how much data it has.
     */
    private fun ridge(x: List<DoubleArray>, y: List<Double>): DoubleArray {
        val n = x.firstOrNull()?.size ?: return DoubleArray(1 + CarbKind.entries.size)
        val a = Array(n) { DoubleArray(n) }
        val b = DoubleArray(n)
        for ((row, target) in x.zip(y)) {
            for (i in 0 until n) {
                b[i] += row[i] * target
                for (j in 0 until n) a[i][j] += row[i] * row[j]
            }
        }
        for (i in 0 until n) a[i][i] += RIDGE * a[i][i] + 1e-6
        return solve(a, b)
    }

    /** Gaussian elimination with partial pivoting; a singular direction stays 0. */
    private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = b.size
        for (col in 0 until n) {
            val pivot = (col until n).maxByOrNull { abs(a[it][col]) }!!
            if (abs(a[pivot][col]) < 1e-9) continue
            a[col] = a[pivot].also { a[pivot] = a[col] }
            b[col] = b[pivot].also { b[pivot] = b[col] }
            for (r in 0 until n) if (r != col) {
                val f = a[r][col] / a[col][col]
                for (c in col until n) a[r][c] -= f * a[col][c]
                b[r] -= f * b[col]
            }
        }
        return DoubleArray(n) { i -> if (abs(a[i][i]) < 1e-9) 0.0 else b[i] / a[i][i] }
    }
}

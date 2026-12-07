package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * «Советы» (owner request 2026-12-02: «вкладку советы — с анализом графика и
 * рекомендациями»): the last [DAYS] days read the way a diabetes clinic reads them —
 * the international consensus targets (Battelino et al., Diabetes Care 2019: TIR > 70 %,
 * TBR < 4 %, < 54 mg/dL < 1 %, CV ≤ 36 %), the 24-h profile (AGP), and the patterns in the
 * owner's own records: when glucose runs high or low, what meals do, how the shots are
 * timed, what the diary misses.
 *
 * Observations and things to try or to discuss with the doctor — never a new dose.
 */
object GlucoseInsights {
    const val DAYS = 14L

    data class Overview(
        val days: Int,
        val readings: Int,
        /** Share of the period the CGM covered, %. */
        val coveragePercent: Int,
        val meanMgDl: Double,
        /** Coefficient of variation, %. */
        val cvPercent: Double,
        /** Glucose management indicator (≈ HbA1c), %. */
        val gmiPercent: Double,
        val veryLowPercent: Double,
        val lowPercent: Double,
        val inRangePercent: Double,
        val highPercent: Double,
        val veryHighPercent: Double,
    )

    /** The 24-h profile: percentiles of every reading in that clock hour. */
    data class HourStat(val hour: Int, val p10: Double, val p25: Double, val median: Double, val p75: Double, val p90: Double, val count: Int)

    enum class Level { ALERT, WARN, INFO, GOOD }

    data class Insight(val level: Level, val title: String, val text: String, val action: String? = null)

    data class Report(val overview: Overview?, val profile: List<HourStat>, val insights: List<Insight>)

    const val VERY_LOW_MG_DL = 54.0
    const val LOW_MG_DL = 70.0
    const val VERY_HIGH_MG_DL = 250.0
    const val TIR_TARGET = 70.0
    const val TBR_TARGET = 4.0
    const val VERY_LOW_TARGET = 1.0
    const val CV_TARGET = 36.0

    fun analyze(
        cgm: List<Measurement>,
        meals: List<CarbMeal>,
        doses: List<InsulinDose>,
        lowMgDl: Double,
        highMgDl: Double,
        zone: ZoneId,
        now: Instant,
        english: Boolean,
        dawn: DawnPhenomenon.Result? = null,
        basal: BasalDrift.Suggestion? = null,
        days: Long = DAYS,
    ): Report {
        val from = now.minus(Duration.ofDays(days))
        val all = MeterRecalibration.apply(cgm)
        val series = all.filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis && it.measuredAt in from..now }
            .sortedBy { it.measuredAt }
        val t = Texts(english)
        if (series.size < MIN_READINGS) {
            return Report(null, emptyList(), listOf(Insight(Level.INFO, t.notEnoughTitle, t.notEnough(days))))
        }
        val m = meals.filter { it.eatenAt in from..now }
        val d = doses.filter { it.injectedAt in from..now }
        val overview = overview(series, from, now)
        val profile = profile(series, zone)
        val fmt = Fmt(english)
        val insights = buildList {
            addAll(rangeInsights(overview, t, fmt))
            addAll(timeOfDay(series, zone, lowMgDl, highMgDl, overview, t))
            lows(series, d, m, zone, lowMgDl, t)?.let(::add)
            meals(series, m, d, highMgDl, t, fmt)?.let(::add)
            lateFastCarbs(m, d, t)?.let(::add)
            stacking(d, m, t)?.let(::add)
            dawn?.takeIf { it.present }?.medianRiseMgDl?.let { add(Insight(Level.INFO, t.dawnTitle, t.dawn(fmt.delta(it)), t.dawnAction)) }
            basalInsight(basal, t)?.let(::add)
            diary(series, d, zone, t)?.let(::add)
            // The raw sensor against the meter — not the recalibrated series, which is the meter.
            sensor(cgm, from, now, t, fmt)?.let(::add)
        }.sortedBy { it.level.ordinal }
        return Report(overview, profile, insights)
    }

    // ------------------------------------------------------------------ numbers

    private fun overview(s: List<Measurement>, from: Instant, now: Instant): Overview {
        val v = s.map { it.valueMgDl }
        val mean = v.average()
        val sd = sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size)
        fun pct(p: (Double) -> Boolean) = v.count(p) * 100.0 / v.size
        val minutes = Duration.between(maxOf(from, s.first().measuredAt), now).toMinutes().coerceAtLeast(1)
        val step = medianStepMinutes(s)
        return Overview(
            days = (minutes / 1440.0).roundToInt().coerceAtLeast(1),
            readings = v.size,
            coveragePercent = (v.size * step * 100.0 / minutes).roundToInt().coerceAtMost(100),
            meanMgDl = mean,
            cvPercent = sd / mean * 100,
            gmiPercent = 3.31 + 0.02392 * mean,
            veryLowPercent = pct { it < VERY_LOW_MG_DL },
            lowPercent = pct { it >= VERY_LOW_MG_DL && it < LOW_MG_DL },
            inRangePercent = pct { it in LOW_MG_DL..180.0 },
            highPercent = pct { it > 180.0 && it <= VERY_HIGH_MG_DL },
            veryHighPercent = pct { it > VERY_HIGH_MG_DL },
        )
    }

    private fun medianStepMinutes(s: List<Measurement>): Double {
        val gaps = s.zipWithNext { a, b -> Duration.between(a.measuredAt, b.measuredAt).toSeconds() / 60.0 }.filter { it > 0 && it < 30 }.sorted()
        return gaps.getOrNull(gaps.size / 2) ?: 5.0
    }

    private fun profile(s: List<Measurement>, zone: ZoneId): List<HourStat> =
        s.groupBy { it.measuredAt.atZone(zone).hour }.toSortedMap().mapNotNull { (h, list) ->
            val v = list.map { it.valueMgDl }.sorted()
            if (v.size < 3) null else HourStat(h, q(v, 0.1), q(v, 0.25), q(v, 0.5), q(v, 0.75), q(v, 0.9), v.size)
        }

    private fun q(sorted: List<Double>, p: Double): Double {
        val pos = p * (sorted.size - 1)
        val i = pos.toInt()
        return if (i + 1 >= sorted.size) sorted.last() else sorted[i] + (sorted[i + 1] - sorted[i]) * (pos - i)
    }

    // ------------------------------------------------------------------ insights

    private fun rangeInsights(o: Overview, t: Texts, f: Fmt): List<Insight> = buildList {
        val below = o.veryLowPercent + o.lowPercent
        val above = o.highPercent + o.veryHighPercent
        if (o.veryLowPercent > VERY_LOW_TARGET || below > TBR_TARGET) {
            add(Insight(Level.ALERT, t.belowTitle, t.below(f.pct(below), f.pct(o.veryLowPercent)), t.belowAction))
        }
        if (o.inRangePercent >= TIR_TARGET) {
            add(Insight(Level.GOOD, t.tirGoodTitle, t.tirGood(f.pct(o.inRangePercent))))
        } else {
            add(Insight(Level.WARN, t.tirLowTitle, t.tirLow(f.pct(o.inRangePercent), f.pct(above), f.pct(below)), if (above > below) t.tirLowActionHigh else t.belowAction))
        }
        if (o.cvPercent > CV_TARGET) {
            add(Insight(Level.WARN, t.cvTitle, t.cv(f.pct(o.cvPercent)), t.cvAction))
        }
        if (o.coveragePercent < 70) add(Insight(Level.INFO, t.coverageTitle, t.coverage(o.coveragePercent)))
    }

    private enum class Block(val from: Int, val until: Int) { NIGHT(0, 6), MORNING(6, 11), DAY(11, 17), EVENING(17, 24) }

    private fun timeOfDay(s: List<Measurement>, zone: ZoneId, low: Double, high: Double, o: Overview, t: Texts): List<Insight> {
        val byBlock = Block.entries.associateWith { b -> s.filter { it.measuredAt.atZone(zone).hour in b.from until b.until }.map { it.valueMgDl } }
            .filterValues { it.size >= 12 }
        if (byBlock.size < 2) return emptyList()
        fun share(v: List<Double>, p: (Double) -> Boolean) = v.count(p) * 100.0 / v.size
        val highs = byBlock.mapValues { (_, v) -> share(v) { it > high } }
        val lows = byBlock.mapValues { (_, v) -> share(v) { it < low } }
        val overallHigh = share(s.map { it.valueMgDl }) { it > high }
        return buildList {
            highs.maxByOrNull { it.value }?.takeIf { it.value >= 25 && it.value >= overallHigh + 10 }?.let { (b, p) ->
                add(Insight(Level.WARN, t.highWhenTitle(b.ordinal), t.highWhen(b.ordinal, p.roundToInt(), overallHigh.roundToInt()), t.highWhenAction(b.ordinal)))
            }
            lows.maxByOrNull { it.value }?.takeIf { it.value >= 4 }?.let { (b, p) ->
                add(Insight(Level.WARN, t.lowWhenTitle(b.ordinal), t.lowWhen(b.ordinal, p.roundToInt()), t.lowWhenAction(b.ordinal)))
            }
        }
    }

    /** Episodes under [low] for ≥ 15 min: how many, when, and whether a bolus preceded them. */
    private fun lows(s: List<Measurement>, doses: List<InsulinDose>, meals: List<CarbMeal>, zone: ZoneId, low: Double, t: Texts): Insight? {
        val episodes = mutableListOf<Pair<Instant, Instant>>()
        var start: Instant? = null
        var last: Instant? = null
        for (p in s) {
            if (p.valueMgDl < low) {
                if (start == null) start = p.measuredAt
                last = p.measuredAt
            } else if (start != null) {
                if (Duration.between(start, last).toMinutes() >= 15) episodes += start to last!!
                start = null
            }
        }
        if (start != null && Duration.between(start, last).toMinutes() >= 15) episodes += start to last!!
        if (episodes.isEmpty()) return null
        val night = episodes.count { it.first.atZone(zone).hour < 6 }
        val afterBolus = episodes.count { (st, _) ->
            doses.any { it.isBolus && it.units >= 1 && it.injectedAt in st.minus(Duration.ofHours(4))..st }
        }
        val afterMealBolus = episodes.count { (st, _) ->
            meals.any { it.eatenAt in st.minus(Duration.ofHours(4))..st } &&
                doses.any { it.isBolus && it.injectedAt in st.minus(Duration.ofHours(4))..st }
        }
        val level = if (episodes.size >= 3) Level.WARN else Level.INFO
        return Insight(level, t.lowsTitle(episodes.size), t.lows(episodes.size, night, afterBolus, afterMealBolus), t.lowsAction(night > episodes.size / 2))
    }

    /** One meal's response: rise from its start to the 3-h peak, and how early its bolus came. */
    private data class MealResponse(val meal: CarbMeal, val riseMgDl: Double, val peakMgDl: Double, val preBolusMin: Long?)

    private fun meals(s: List<Measurement>, meals: List<CarbMeal>, doses: List<InsulinDose>, high: Double, t: Texts, f: Fmt): Insight? {
        val merged = mergeMeals(meals).filter { it.carbsGrams >= 10 }
        val responses = merged.mapNotNull { meal ->
            val start = CgmSampling.valueAt(s, meal.eatenAt, 5, 20) ?: return@mapNotNull null
            val window = s.filter { it.measuredAt > meal.eatenAt && it.measuredAt <= meal.eatenAt.plus(Duration.ofHours(3)) }
            if (window.size < 6) return@mapNotNull null
            val peak = window.maxOf { it.valueMgDl }
            val bolus = doses.filter { it.isBolus && it.injectedAt in meal.eatenAt.minus(Duration.ofMinutes(60))..meal.eatenAt.plus(Duration.ofMinutes(20)) }
                .minByOrNull { abs(Duration.between(it.injectedAt, meal.eatenAt).toMinutes()) }
            MealResponse(meal, peak - start, peak, bolus?.let { Duration.between(it.injectedAt, meal.eatenAt).toMinutes() })
        }
        if (responses.size < 3) return null
        val rise = responses.map { it.riseMgDl }.sorted().let { it[it.size / 2] }
        val over = responses.count { it.peakMgDl > high }
        val noBolus = responses.count { it.preBolusMin == null }
        val early = responses.filter { (it.preBolusMin ?: -1) >= 15 }.map { it.riseMgDl }.sorted()
        val late = responses.filter { it.preBolusMin != null && it.preBolusMin < 15 }.map { it.riseMgDl }.sorted()
        // Shown only when the earlier shot really did better: the other way round it is the meal
        // size speaking (the big meals got the early shots), not the timing.
        val earlyHelps = early.size >= 2 && late.size >= 2 && early[early.size / 2] < late[late.size / 2]
        val timing = if (earlyHelps) t.mealTiming(f.delta(early[early.size / 2]), f.delta(late[late.size / 2])) else ""
        val level = if (over * 2 >= responses.size) Level.WARN else Level.INFO
        val action = when {
            earlyHelps && early[early.size / 2] + 18 < late[late.size / 2] -> t.mealActionEarlier
            over * 2 >= responses.size -> t.mealActionHigh
            else -> null
        }
        return Insight(level, t.mealTitle, t.meal(responses.size, f.delta(rise), over, noBolus) + timing, action)
    }

    /** Fast carbs ≥ 10 g eaten 45 min–3 h after a bolus with no shot of their own (the persimmon case). */
    private fun lateFastCarbs(meals: List<CarbMeal>, doses: List<InsulinDose>, t: Texts): Insight? {
        val late = meals.filter { m ->
            m.kind == CarbKind.FAST && m.carbsGrams >= 10 &&
                doses.none { it.isBolus && it.injectedAt in m.eatenAt.minus(Duration.ofMinutes(45))..m.eatenAt.plus(Duration.ofMinutes(20)) } &&
                doses.any { it.isBolus && it.injectedAt in m.eatenAt.minus(Duration.ofHours(3))..m.eatenAt.minus(Duration.ofMinutes(45)) }
        }
        if (late.isEmpty()) return null
        return Insight(Level.INFO, t.lateFastTitle, t.lateFast(late.size), t.lateFastAction)
    }

    /** A bolus within 2 h of the previous one, with no meal around it: correction stacking. */
    private fun stacking(doses: List<InsulinDose>, meals: List<CarbMeal>, t: Texts): Insight? {
        val boluses = doses.filter { it.isBolus }.sortedBy { it.injectedAt }
        val stacked = boluses.zipWithNext().count { (a, b) ->
            Duration.between(a.injectedAt, b.injectedAt).toMinutes() in 10 until 120 &&
                meals.none { it.eatenAt in b.injectedAt.minus(Duration.ofMinutes(30))..b.injectedAt.plus(Duration.ofMinutes(30)) }
        }
        if (stacked < 2) return null
        return Insight(Level.WARN, t.stackTitle, t.stack(stacked), t.stackAction)
    }

    private fun basalInsight(s: BasalDrift.Suggestion?, t: Texts): Insight? = when (s) {
        is BasalDrift.Suggestion.Change -> Insight(Level.INFO, t.basalTitle, t.basalChange(s.deltaUnits > 0), t.basalAction)
        is BasalDrift.Suggestion.Direction -> Insight(Level.INFO, t.basalTitle, t.basalChange(s.increase), t.basalAction)
        BasalDrift.Suggestion.Uneven -> Insight(Level.INFO, t.basalTitle, t.basalUneven, t.basalAction)
        BasalDrift.Suggestion.Fine -> Insight(Level.GOOD, t.basalTitle, t.basalFine)
        else -> null
    }

    /** Days with CGM but no bolus or no basal recorded: the analysis can't see those days. */
    private fun diary(s: List<Measurement>, doses: List<InsulinDose>, zone: ZoneId, t: Texts): Insight? {
        val cgmDays = s.groupBy { it.measuredAt.atZone(zone).toLocalDate() }.filterValues { it.size >= 100 }.keys
        if (cgmDays.size < 2) return null
        val bolusDays = doses.filter { it.isBolus }.map { it.injectedAt.atZone(zone).toLocalDate() }.toSet()
        val basalDays = doses.filter { !it.isBolus }.map { it.injectedAt.atZone(zone).toLocalDate() }.toSet()
        val noBolus = cgmDays.filter { it !in bolusDays }.sorted()
        // Basal: a long insulin may be once a day — a day counts as missed only between recorded ones.
        val noBasal = if (basalDays.isEmpty()) emptyList() else cgmDays.filter { it !in basalDays && it > basalDays.min() }.sorted()
        if (noBolus.isEmpty() && noBasal.isEmpty()) return null
        return Insight(Level.WARN, t.diaryTitle, t.diary(noBolus, noBasal), t.diaryAction)
    }

    /** The CGM against the meter (raw sensor values, the meter as truth). */
    private fun sensor(all: List<Measurement>, from: Instant, now: Instant, t: Texts, f: Fmt): Insight? {
        val raw = all.filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }.sortedBy { it.measuredAt }
        val pairs = all.filter { it.sourceType == MeasurementSource.MANUAL_METER && it.measuredAt in from..now }.mapNotNull { m ->
            CgmSampling.valueAt(raw, m.measuredAt, 5, 10)?.let { it to m.valueMgDl }
        }
        if (pairs.size < 3) return null
        val mard = pairs.map { (c, m) -> abs(c - m) / m * 100 }.average()
        val bias = pairs.map { (c, m) -> c - m }.average()
        if (mard < 12 && abs(bias) < 10) return Insight(Level.GOOD, t.sensorTitle, t.sensorGood(f.pct(mard), pairs.size))
        return Insight(Level.INFO, t.sensorTitle, t.sensor(f.pct(mard), f.delta(abs(bias)), bias > 0, pairs.size), t.sensorAction)
    }

    private fun mergeMeals(meals: List<CarbMeal>): List<CarbMeal> =
        meals.sortedBy { it.eatenAt }.fold(mutableListOf()) { acc, m ->
            val last = acc.lastOrNull()
            if (last != null && Duration.between(last.eatenAt, m.eatenAt).toMinutes() <= 15) {
                acc[acc.size - 1] = last.copy(carbsGrams = last.carbsGrams + m.carbsGrams)
            } else acc += m
            acc
        }

    private val InsulinDose.isBolus: Boolean get() = InsulinCatalog.byId(profileId)?.kind?.bolus == true

    private const val MIN_READINGS = 288

    // ------------------------------------------------------------------ wording

    private class Fmt(val english: Boolean) {
        fun pct(v: Double) = if (v < 10) num(v) + " %" else "${v.roundToInt()} %"
        /** A glucose difference in mmol/L. */
        fun delta(mgDl: Double) = num(GlucoseConversion.mgDlToMmol(mgDl)) + if (english) " mmol/L" else " ммоль/л"
        private fun num(v: Double) = String.format(java.util.Locale.ROOT, "%.1f", v).let { if (english) it else it.replace('.', ',') }
    }

    @Suppress("LargeClass")
    private class Texts(val en: Boolean) {
        private fun s(ru: String, english: String) = if (en) english else ru
        /** 1 раз, 2 раза, 5 раз. */
        private fun times(n: Int) = if (en) "$n time" + (if (n == 1) "" else "s") else "$n " + plural(n, "раз", "раза", "раз")
        private fun plural(n: Int, one: String, few: String, many: String) = when {
            n % 10 == 1 && n % 100 != 11 -> one
            n % 10 in 2..4 && n % 100 !in 12..14 -> few
            else -> many
        }
        private fun block(i: Int) = if (en) listOf("at night", "in the morning", "in the afternoon", "in the evening")[i]
        else listOf("ночью", "утром", "днём", "вечером")[i]
        private fun blockTitle(i: Int) = if (en) listOf("Night (0–6)", "Morning (6–11)", "Afternoon (11–17)", "Evening (17–24)")[i]
        else listOf("Ночь (0–6)", "Утро (6–11)", "День (11–17)", "Вечер (17–24)")[i]

        val notEnoughTitle = s("Мало данных", "Not enough data")
        fun notEnough(d: Long) = s("Для анализа нужен хотя бы день показаний сенсора за последние $d дн.", "The analysis needs at least a day of sensor readings in the last $d days.")

        val belowTitle = s("Много времени ниже диапазона", "Too much time below range")
        fun below(p: String, severe: String) = s(
            "Ниже 3,9 ммоль/л — $p времени (цель — меньше 4 %), ниже 3,0 — $severe (цель — меньше 1 %).",
            "Below 3.9 mmol/L $p of the time (target under 4 %), below 3.0 $severe (target under 1 %).",
        )
        val belowAction = s(
            "Это важнее высоких сахаров. Посмотрите блок про гипо ниже и обсудите с врачом, какие дозы снизить.",
            "This matters more than the highs. See the lows below and discuss with your doctor which doses to lower.",
        )
        val tirGoodTitle = s("Время в диапазоне в норме", "Time in range on target")
        fun tirGood(p: String) = s("В диапазоне 3,9–10 — $p времени (цель — больше 70 %).", "In 3.9–10 mmol/L $p of the time (target over 70 %).")
        val tirLowTitle = s("Время в диапазоне ниже цели", "Time in range below target")
        fun tirLow(p: String, above: String, below: String) = s(
            "В диапазоне 3,9–10 — $p времени (цель — больше 70 %); выше — $above, ниже — $below.",
            "In 3.9–10 mmol/L $p of the time (target over 70 %); above $above, below $below.",
        )
        val tirLowActionHigh = s(
            "Больше всего теряется на высоких сахарах — смотрите, в какое время и после чего (ниже).",
            "Most is lost to highs — see when and after what (below).",
        )
        val cvTitle = s("Сахар сильно скачет", "Glucose swings a lot")
        fun cv(p: String) = s("Вариабельность (CV) $p — цель 36 % и меньше. Большие скачки — это и пики, и риск гипо.", "Variability (CV) $p — target 36 % or less. Big swings mean both peaks and a hypo risk.")
        val cvAction = s(
            "Чаще всего помогают укол заранее перед едой, медленные углеводы вместо быстрых и отказ от доколов раньше 2 ч.",
            "What helps most: injecting ahead of meals, slower carbs instead of fast ones, no top-ups before 2 h.",
        )
        val coverageTitle = s("Сенсор работал не всё время", "The sensor didn't cover the whole period")
        fun coverage(p: Int) = s("Показания есть примерно за $p % времени — выводы приблизительные.", "Readings cover about $p % of the time — the conclusions are rough.")

        fun highWhenTitle(b: Int) = s("Высокий сахар: ", "Highs: ") + blockTitle(b)
        fun highWhen(b: Int, p: Int, overall: Int) = s(
            "${block(b).replaceFirstChar { it.uppercase() }} выше диапазона $p % времени — заметно больше, чем в среднем за сутки ($overall %).",
            "${block(b).replaceFirstChar { it.uppercase() }} glucose is above range $p % of the time — clearly more than over the whole day ($overall %).",
        )
        fun highWhenAction(b: Int) = when (b) {
            0 -> s("Ночные высокие — повод проверить базальный (вкладка «Базал») и поздний ужин с жирами.", "High nights point to the basal («Basal» tab) and late fatty dinners.")
            1 -> s("Утро — частое время для подъёма (утренняя заря, завтрак). Попробуйте колоть на завтрак раньше; утренний УК часто нужен сильнее.", "Mornings often run high (dawn, breakfast). Try injecting earlier for breakfast; a stronger morning carb ratio is common.")
            else -> s("Посмотрите, какие приёмы еды в это время дают пик, — в калькуляторе можно рассчитать их со стратегией.", "Check which meals at that time spike — the calculator can plan them with a strategy.")
        }
        fun lowWhenTitle(b: Int) = s("Низкий сахар: ", "Lows: ") + blockTitle(b)
        fun lowWhen(b: Int, p: Int) = s(
            "${block(b).replaceFirstChar { it.uppercase() }} ниже диапазона $p % времени.",
            "${block(b).replaceFirstChar { it.uppercase() }} glucose is below range $p % of the time.",
        )
        fun lowWhenAction(b: Int) = if (b == 0) {
            s("Ночные гипо — главный повод обсудить с врачом дозу базального или вечерний болюс.", "Night lows are the main reason to discuss the basal or the evening bolus with your doctor.")
        } else {
            s("Посмотрите, что было за 2–4 ч до этого: укол на еду или коррекция.", "Look at the 2–4 h before: a meal bolus or a correction.")
        }

        fun lowsTitle(n: Int) = s("Гипо: " + times(n), "Lows: $n episode" + if (n == 1) "" else "s")
        fun lows(n: Int, night: Int, afterBolus: Int, afterMeal: Int) = s(
            "Сахар был ниже 3,9 дольше 15 мин ${times(n)}" + (if (night > 0) ", из них ночью — $night" else "") +
                ". За 4 ч до гипо был болюс: $afterBolus из $n" + (if (afterMeal > 0) ", из них на еду — $afterMeal" else "") + ".",
            "$n episodes under 3.9 for over 15 min" + (if (night > 0) ", $night at night" else "") +
                ". $afterBolus of them had a bolus in the 4 h before" + (if (afterMeal > 0) " ($afterMeal with a meal)" else "") + ".",
        )
        fun lowsAction(mostlyNight: Boolean) = if (mostlyNight) {
            s("Ночные гипо — обсудите с врачом базальный и вечерний болюс.", "Night lows — discuss the basal and the evening bolus with your doctor.")
        } else {
            s("Гипо после болюса — признак, что доза на еду или коррекция была больше нужной. Сверьте УК/ФЧИ с врачом.", "Lows after a bolus mean the meal dose or correction was more than needed. Check the carb ratio / ISF with your doctor.")
        }

        val mealTitle = s("После еды", "After meals")
        fun meal(n: Int, rise: String, over: Int, noBolus: Int) = s(
            "По $n приёмам: сахар поднимается в среднем на $rise, в $over из $n — выше диапазона." +
                (if (noBolus > 0) " Без записанного укола рядом — $noBolus." else ""),
            "Over $n meals: glucose rises by $rise on average, above range in $over of $n." +
                (if (noBolus > 0) " With no shot recorded near them: $noBolus." else ""),
        )
        fun mealTiming(early: String, late: String) = s(
            " Когда укол за 15+ мин до еды — подъём $early, когда позже — $late.",
            " With the shot 15+ min ahead the rise is $early, later — $late.",
        )
        val mealActionEarlier = s(
            "Укол заранее у вас заметно сглаживает пик — колите за 15–20 мин (точное время пишет окно укола и калькулятор).",
            "Injecting ahead clearly flattens your peaks — inject 15–20 min before (the shot dialog and the calculator show the time).",
        )
        val mealActionHigh = s(
            "Больше половины приёмов уходят выше диапазона. Считайте еду в калькуляторе — он подбирает время и деление укола; а УК обсудите с врачом.",
            "Over half the meals go above range. Count meals in the calculator — it picks the timing and the split; discuss the carb ratio with your doctor.",
        )

        val lateFastTitle = s("Быстрые углеводы поздно после укола", "Fast carbs late after a shot")
        fun lateFast(n: Int) = s(
            "${times(n).replaceFirstChar { it.uppercase() }} быстрые углеводы (10+ г) съедены через 45 мин – 3 ч после укола без своего укола. К этому времени пик инсулина прошёл, и они дают подъём.",
            "$n times fast carbs (10+ g) were eaten 45 min – 3 h after a shot without a shot of their own. By then the insulin has peaked, and they spike.",
        )
        val lateFastAction = s(
            "Фрукты и сладкое — вместе с основной едой или со своим уколом. В калькуляторе их можно добавить второй частью «быстрые».",
            "Fruit and sweets — with the main meal or with their own shot. In the calculator add them as a second «fast» part.",
        )

        val stackTitle = s("Доколы раньше 2 часов", "Top-ups before 2 h")
        fun stack(n: Int) = s(
            "${times(n).replaceFirstChar { it.uppercase() }} болюс сделан меньше чем через 2 ч после предыдущего и без еды. Инсулин ещё не дошёл до пика — так легко получить гипо через 2–3 ч.",
            "$n times a bolus came less than 2 h after the previous one, with no food. The insulin hadn't peaked yet — an easy way to a low 2–3 h later.",
        )
        val stackAction = s(
            "Перед доколом смотрите совет на главной: он считает инсулин на борту и прогноз.",
            "Before a top-up check the Home advice: it counts the insulin on board and the forecast.",
        )

        val dawnTitle = s("Утренняя заря", "Dawn phenomenon")
        fun dawn(rise: String) = s("В ночи без еды сахар с 3 до 8 ч поднимается в среднем на $rise.", "On fasted nights glucose rises by $rise on average from 3 to 8 am.")
        val dawnAction = s(
            "Длинный базальный не может прицельно закрыть утро без риска ночных гипо — обсудите с врачом время укола базального или ранний болюс.",
            "A long basal can't target the morning without night lows — discuss the basal timing or an early bolus with your doctor.",
        )

        val basalTitle = s("Базальный", "Basal")
        fun basalChange(increase: Boolean) = s(
            "В спокойные часы без еды и уколов сахар " + (if (increase) "растёт" else "падает") + " — базального, похоже, " + (if (increase) "не хватает" else "слишком много") + ".",
            "In the quiet hours without food or shots glucose " + (if (increase) "rises" else "falls") + " — the basal looks " + (if (increase) "too weak" else "too strong") + ".",
        )
        val basalUneven = s("В одно время суток базального не хватает, в другое — много: дело в распределении, а не в общей дозе.", "One part of the day needs more basal, another less: the shape, not the total.")
        val basalFine = s("В спокойные часы сахар ровный — базальный подобран хорошо.", "Glucose is flat in the quiet hours — the basal fits.")
        val basalAction = s("Подробности — Калькулятор → «Базал». Дозу базального меняйте с врачом.", "Details: Calculator → «Basal». Change the basal with your doctor.")

        val diaryTitle = s("Пробелы в дневнике", "Gaps in the diary")
        fun diary(noBolus: List<LocalDate>, noBasal: List<LocalDate>) = buildString {
            val f = java.time.format.DateTimeFormatter.ofPattern("dd.MM")
            if (noBolus.isNotEmpty()) append(s("Дни с сенсором, но без записанных болюсов: ", "Days with the sensor but no bolus recorded: ") + noBolus.joinToString(", ") { it.format(f) } + ". ")
            if (noBasal.isNotEmpty()) append(s("Без записи базального: ", "No basal recorded: ") + noBasal.joinToString(", ") { it.format(f) } + ".")
        }.trim()
        val diaryAction = s(
            "Без этих записей приложение видит «сахар без инсулина» и хуже считает УК, ФЧИ и прогноз. Добавьте пропущенное в «Журнал», если помните.",
            "Without them the app sees «glucose without insulin» and estimates the ratios and the forecast worse. Add what you remember in the Journal.",
        )

        val sensorTitle = s("Сенсор и глюкометр", "Sensor vs meter")
        fun sensorGood(mard: String, n: Int) = s("Сенсор близок к глюкометру: среднее расхождение $mard по $n замерам.", "The sensor agrees with the meter: mean difference $mard over $n checks.")
        fun sensor(mard: String, bias: String, high: Boolean, n: Int) = s(
            "Среднее расхождение с глюкометром $mard по $n замерам; сенсор в среднем " + (if (high) "завышает" else "занижает") + " на $bias.",
            "Mean difference from the meter $mard over $n checks; the sensor reads $bias " + (if (high) "high" else "low") + " on average.",
        )
        val sensorAction = s(
            "Перед уколом-коррекцией проверяйте пальцем; каждое значение глюкометра приложение использует как калибровку.",
            "Check with a finger-stick before a correction; every meter value is used as a calibration.",
        )
    }
}

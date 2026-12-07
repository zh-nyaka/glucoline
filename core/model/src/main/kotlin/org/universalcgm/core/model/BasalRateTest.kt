package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID

/**
 * Basal-rate test (owner request 2026-11-27, method from mySugr's guide:
 * https://www.mysugr.com/blog/basal-rate-testing).
 *
 * The idea: fast during a chosen time window with no bolus on board — any glucose
 * drift is then attributable to the basal insulin. With a CGM the hourly fingersticks
 * are unnecessary; the per-minute data does it automatically.
 *
 * **Abort criteria during the test:**
 * - glucose < 70 mg/dL (3.9 mmol/L) — treat the low, basal is too strong;
 * - glucose > 250 mg/dL (13.9 mmol/L) — correct, basal is too weak.
 *
 * **Evaluation after the test:**
 * - drift > +30 mg/dL → basal too low, increase by 5–10% (pen);
 * - drift < −30 mg/dL → basal too high, decrease by 5–10% (pen);
 * - within ±30 mg/dL → basal is right for this time window.
 *
 * The day is split into 4 sections (morning/afternoon/evening/night), each tested on a
 * different day. Educational method, not medical advice.
 */
object BasalRateTest {

    /** A completed (or aborted) test session with its analysis. */
    data class Result(
        val startedAt: Instant,
        val endedAt: Instant,
        /** Glucose at the start, mg/dL (null if no CGM data). */
        val startMgDl: Double?,
        /** Glucose at the end, mg/dL (null if no CGM data). */
        val endMgDl: Double?,
        /** Drift = end − start, mg/dL (null when data is missing). */
        val driftMgDl: Double?,
        /** The outcome. */
        val verdict: Verdict,
        /** The time-of-day section this test covered. */
        val section: String,
    ) {
        enum class Verdict {
            /** Drift within ±30 mg/dL — basal is right. */
            STABLE,
            /** Drift > +30 — basal too low. */
            RISING,
            /** Drift < −30 — basal too high. */
            FALLING,
            /** Aborted: went below 70 mg/dL. */
            ABORTED_LOW,
            /** Aborted: went above 250 mg/dL. */
            ABORTED_HIGH,
            /** Not enough CGM data to evaluate. */
            NO_DATA,
        }
    }

    /** The 4 standard time sections (mySugr). */
    data class Section(val label: String, val labelEn: String, val startHour: Int, val endHour: Int)

    val SECTIONS = listOf(
        Section("утро", "morning", 6, 12),
        Section("день", "afternoon", 12, 17),
        Section("вечер", "evening", 16, 22),
        Section("ночь", "night", 22, 24),
    )

    /** Thresholds, mg/dL. */
    const val ABORT_LOW_MG_DL = 70.0
    const val ABORT_HIGH_MG_DL = 250.0
    const val DRIFT_THRESHOLD_MG_DL = 30.0
    const val START_MIN_MG_DL = 90.0
    const val START_MAX_MG_DL = 180.0

    /**
     * Precondition check before starting: no recent bolus, no recent meal, glucose in
     * the starting range, trend stable.
     *
     * @param english the wording of the returned problems (owner request 2026-12-07:
     * the English UI must not show Russian hints).
     * @return a list of unmet conditions (empty = all good, ready to start)
     */
    fun checkPreconditions(
        glucoseMgDl: Double?,
        trendMgDlPerMin: Double?,
        lastBolusMinutesAgo: Long?,
        lastMealMinutesAgo: Long?,
        english: Boolean = false,
    ): List<String> {
        val problems = mutableListOf<String>()
        if (glucoseMgDl == null) {
            problems.add(if (english) "no fresh CGM data" else "нет свежих данных CGM")
            return problems
        }
        if (glucoseMgDl < START_MIN_MG_DL || glucoseMgDl > START_MAX_MG_DL) {
            problems.add(
                if (english) {
                    "glucose ${GlucoseAdvice.mgDlToMmol(glucoseMgDl)} outside the 5–10 mmol/L start range"
                } else {
                    "глюкоза ${GlucoseAdvice.mgDlToMmol(glucoseMgDl)} вне диапазона старта 5–10 ммоль/л"
                },
            )
        }
        if (trendMgDlPerMin != null && kotlin.math.abs(trendMgDlPerMin) > 0.5) {
            problems.add(
                if (english) {
                    "glucose is not stable (trend ${"%.1f".format(trendMgDlPerMin)} mg/dL/min)"
                } else {
                    "глюкоза не стабильна (тренд ${"%.1f".format(trendMgDlPerMin)} мг/дл/мин)"
                },
            )
        }
        if (lastBolusMinutesAgo != null && lastBolusMinutesAgo < 240) {
            problems.add(
                if (english) "bolus was ${lastBolusMinutesAgo / 60} h ago (need ≥ 4 h)"
                else "болюс был ${lastBolusMinutesAgo / 60} ч назад (нужно ≥ 4 ч)",
            )
        }
        if (lastMealMinutesAgo != null && lastMealMinutesAgo < 240) {
            problems.add(
                if (english) "meal was ${lastMealMinutesAgo / 60} h ago (need ≥ 4 h)"
                else "еда была ${lastMealMinutesAgo / 60} ч назад (нужно ≥ 4 ч)",
            )
        }
        return problems
    }

    /**
     * Analyzes the glucose data from a completed test window.
     *
     * @param glucose CGM measurements in the test window (any order)
     * @param startedAt when the test began
     * @param endedAt when the test ended (or was aborted)
     */
    fun analyze(
        glucose: List<Measurement>,
        startedAt: Instant,
        endedAt: Instant,
        english: Boolean = false,
    ): Result {
        val sorted = glucose
            .filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }
            .filter { it.measuredAt >= startedAt && it.measuredAt <= endedAt }
            .sortedBy { it.measuredAt }
        if (sorted.isEmpty()) {
            return Result(startedAt, endedAt, null, null, null, Result.Verdict.NO_DATA, sectionFor(startedAt, english))
        }
        val start = sorted.first().valueMgDl
        val end = sorted.last().valueMgDl
        val min = sorted.minOf { it.valueMgDl }
        val max = sorted.maxOf { it.valueMgDl }
        val drift = end - start

        val verdict = when {
            min < ABORT_LOW_MG_DL -> Result.Verdict.ABORTED_LOW
            max > ABORT_HIGH_MG_DL -> Result.Verdict.ABORTED_HIGH
            drift > DRIFT_THRESHOLD_MG_DL -> Result.Verdict.RISING
            drift < -DRIFT_THRESHOLD_MG_DL -> Result.Verdict.FALLING
            else -> Result.Verdict.STABLE
        }
        return Result(startedAt, endedAt, start, end, drift, verdict, sectionFor(startedAt, english))
    }

    /** The time-of-day section label for a given instant. */
    fun sectionFor(at: Instant, english: Boolean): String {
        val hour = at.atZone(java.time.ZoneId.systemDefault()).hour
        val sec = SECTIONS.lastOrNull { hour >= it.startHour && hour < it.endHour }
            ?: SECTIONS.last()
        return if (english) sec.labelEn else sec.label
    }

    /** The recommendation text for a verdict. */
    fun recommendation(result: Result, english: Boolean = false): String {
        val drift = result.driftMgDl ?: return if (english) "Not enough data" else "Недостаточно данных"
        val mmol = "%.1f".format(GlucoseAdvice.mgDlToMmol(drift))
        return when (result.verdict) {
            Result.Verdict.STABLE ->
                if (english) "Drift ${mmol} mmol/L — basal is right for this time window"
                else "Сдвиг ${mmol} ммоль/л — базальная доза верна для этого времени"
            Result.Verdict.RISING ->
                if (english) "Rose ${mmol} mmol/L — basal too low, increase by 5–10%"
                else "Выросла на ${mmol} ммоль/л — базальная доза мала, увеличьте на 5–10%"
            Result.Verdict.FALLING ->
                if (english) "Fell ${mmol} mmol/L — basal too high, decrease by 5–10%"
                else "Упала на ${mmol} ммоль/л — базальная доза велика, уменьшите на 5–10%"
            Result.Verdict.ABORTED_LOW ->
                if (english) "Aborted: went below 3.9 mmol/L — basal too strong for this time"
                else "Прерван: ниже 3,9 ммоль/л — базальная доза избыточна в это время"
            Result.Verdict.ABORTED_HIGH ->
                if (english) "Aborted: went above 13.9 mmol/L — basal too weak for this time"
                else "Прерван: выше 13,9 ммоль/л — базальная доза недостаточна в это время"
            Result.Verdict.NO_DATA ->
                if (english) "Not enough CGM data in the test window" else "Недостаточно данных CGM за период"
        }
    }
}

/** A stored basal test session (persisted like insulin doses). */
data class BasalTestSession(
    val id: UUID,
    val startedAt: Instant,
    val endedAt: Instant,
) {
    init {
        require(endedAt > startedAt) { "end must be after start" }
    }
}

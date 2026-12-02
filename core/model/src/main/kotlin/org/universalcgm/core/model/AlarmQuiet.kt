package org.universalcgm.core.model

import java.time.Duration
import java.time.Instant

/**
 * May a repeating glucose alarm stay quiet? (owner request 2026-12-01: «если на тревогу
 * отреагировали, нажали на уведомление и выполнили действие — углеводы или инсулин — то не
 * обязательно повторно включать тревогу, если ничего катастрофического не происходит…
 * если по прогнозу выровняется менее чем через час и уровень не опасен — можно подождать».)
 *
 * Quiet only when ALL hold — otherwise the alarm repeats as before:
 * 1. the alarm was acknowledged (tap, «Отключить сигнал», swipe);
 * 2. a treatment was recorded for it — a bolus for HIGH, food for LOW — from
 *    [ACTION_BEFORE_MIN] before the alarm on (logged first, tapped later counts);
 * 3. not longer than [QUIET_MAX_MIN] since that treatment;
 * 4. nothing dangerous now: not ≤ [URGENT_LOW_MG_DL] / ≥ [URGENT_HIGH_MG_DL]; HIGH not up by
 *    [RISE_BREAKTHROUGH_MG_DL] (5 mmol/L) since the acknowledgement; LOW not falling faster
 *    than [FAST_FALL_MG_DL_PER_MIN];
 * 5. the forecast with the recorded insulin and food comes back into the range within
 *    [SETTLE_WITHIN_MIN] and never reaches a dangerous level — a forecast that doesn't is
 *    the «obvious under-compensation» case. No forecast = no quiet.
 *
 * Every check runs on every new value, so a breakthrough rings at once, not at the next
 * scheduled repeat.
 */
object AlarmQuiet {
    enum class Kind { LOW, HIGH }

    enum class Reason {
        QUIET, NOT_ACKNOWLEDGED, NO_TREATMENT, TOO_LONG, URGENT_LEVEL, RISING_FAST, FALLING_FAST, NO_FORECAST, NOT_SETTLING,
    }

    data class Decision(val quiet: Boolean, val reason: Reason, val settlesInMinutes: Int? = null)

    const val ACTION_BEFORE_MIN = 15L
    const val QUIET_MAX_MIN = 120L
    const val URGENT_LOW_MG_DL = 54.0
    const val URGENT_HIGH_MG_DL = 300.0
    const val RISE_BREAKTHROUGH_MG_DL = 90.0
    const val FAST_FALL_MG_DL_PER_MIN = -2.0
    const val SETTLE_WITHIN_MIN = 60

    fun decide(
        kind: Kind,
        raisedAt: Instant,
        acknowledgedAt: Instant?,
        /** Glucose when the alarm was acknowledged (or raised), mg/dL. */
        baselineMgDl: Double,
        nowMgDl: Double,
        trendMgDlPerMin: Double?,
        now: Instant,
        doses: List<InsulinDose>,
        meals: List<CarbMeal>,
        /** The forecast from now with the recorded insulin and food; null = none available. */
        forecast: List<GlucosePoint>?,
        lowMgDl: Double,
        highMgDl: Double,
    ): Decision {
        if (acknowledgedAt == null || acknowledgedAt < raisedAt) return Decision(false, Reason.NOT_ACKNOWLEDGED)
        val from = raisedAt.minus(Duration.ofMinutes(ACTION_BEFORE_MIN))
        val treatedAt = when (kind) {
            Kind.HIGH -> doses.filter { it.injectedAt in from..now && InsulinCatalog.byId(it.profileId)?.kind?.bolus == true }
                .maxOfOrNull { it.injectedAt }
            Kind.LOW -> meals.filter { it.eatenAt in from..now }.maxOfOrNull { it.eatenAt }
        } ?: return Decision(false, Reason.NO_TREATMENT)
        if (Duration.between(treatedAt, now).toMinutes() > QUIET_MAX_MIN) return Decision(false, Reason.TOO_LONG)
        if (nowMgDl <= URGENT_LOW_MG_DL || nowMgDl >= URGENT_HIGH_MG_DL) return Decision(false, Reason.URGENT_LEVEL)
        if (kind == Kind.HIGH && nowMgDl - baselineMgDl >= RISE_BREAKTHROUGH_MG_DL) return Decision(false, Reason.RISING_FAST)
        if (kind == Kind.LOW && (trendMgDlPerMin ?: 0.0) <= FAST_FALL_MG_DL_PER_MIN) return Decision(false, Reason.FALLING_FAST)
        if (forecast.isNullOrEmpty()) return Decision(false, Reason.NO_FORECAST)
        val dangerous = forecast.any { it.mgDl <= URGENT_LOW_MG_DL || it.mgDl >= URGENT_HIGH_MG_DL }
        val settles = forecast.firstOrNull { it.minute <= SETTLE_WITHIN_MIN && it.mgDl in lowMgDl..highMgDl }?.minute
        return if (!dangerous && settles != null) Decision(true, Reason.QUIET, settles) else Decision(false, Reason.NOT_SETTLING)
    }
}

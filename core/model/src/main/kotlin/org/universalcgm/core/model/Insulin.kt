package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID
import kotlin.math.exp

/**
 * Insulin action profiles and the curve math behind them (owner request 2026-11-26:
 * visualize injections on the chart — each insulin its own curve, bolus and basal never
 * merged, so overlapping actions are visible).
 *
 * ## Curve model
 *
 * The "exponential insulin model" by Dragan Maksimović (dm61), as used by LoopKit/Loop
 * and AndroidAPS (LoopKit `InsulinKit/ExponentialInsulinModel.swift`, MIT): given a
 * [peak][InsulinProfile.peakMinutes] and a [duration][InsulinProfile.durationMinutes],
 * the fraction of total effect remaining (IOB) after t minutes is
 *
 * ```
 * τ = p·(1 − p/D) / (1 − 2p/D)
 * a = 2τ/D
 * S = 1 / (1 − a + (1 + a)·e^(−D/τ))
 * IOB(t) = 1 − S(1−a)·( (t²/(τD(1−a)) − t/τ − 1)·e^(−t/τ) + 1 ),  0 ≤ t ≤ D
 * ```
 *
 * (t measured after a small absorption [delay][InsulinProfile.delayMinutes]; IOB is 1
 * before and 0 after D.) The glucose-lowering **activity** (units per minute per unit
 * dosed) is −dIOB/dt; the analytic form used here is verified against the numeric
 * derivative in `InsulinActionTest`.
 *
 * ## Profile parameters
 *
 * Rapid-acting presets follow LoopKit `ExponentialInsulinModelPreset.swift` (adult
 * rapid-acting: peak 75 min, action 360 min; Fiasp: 55/360). Short/NPH/basal parameters
 * are approximations from the manufacturers' published pharmacokinetics (SPC/label):
 * regular human insulin peaks ~2–3 h over ~8 h; NPH ~4–6 h over ~12–16 h; glargine U100
 * ~24 h; U300 ~30–36 h; detemir ~14–24 h (dose-dependent); degludec ≥42 h. Basal curves
 * have no true peak — the low broad hump is a modeling approximation, good enough to
 * see overlap, not for dosing decisions.
 */
enum class InsulinKind(val bolus: Boolean) {
    /** Rapid analogs (Fiasp, aspart, lispro…). */
    RAPID(bolus = true),
    /** Short plain human insulins (Actrapid class). */
    SHORT(bolus = true),
    /** NPH/isophane intermediates. */
    INTERMEDIATE(bolus = false),
    /** Long flat basals. */
    LONG(bolus = false),
}

/**
 * One insulin's action parameters. [peakMinutes] and [durationMinutes] are counted from
 * the end of [delayMinutes] after injection; total visible span is delay + duration.
 */
data class InsulinProfile(
    val id: String,
    /** Display name in ru. */
    val name: String,
    /** Display name in en (owner request 2026-11-26). */
    val nameEn: String = name,
    val kind: InsulinKind,
    val peakMinutes: Int,
    val durationMinutes: Int,
    val delayMinutes: Int = 10,
)

/** One recorded injection. */
data class InsulinDose(
    val id: UUID,
    val injectedAt: Instant,
    /** [InsulinProfile.id] of the injected insulin. */
    val profileId: String,
    val units: Double,
) {
    init {
        require(units > 0 && units.isFinite()) { "units must be positive" }
    }
}

/** The built-in catalog; ids are stable storage keys. */
object InsulinCatalog {
    val all: List<InsulinProfile> = listOf(
        // Rapid analogs — LoopKit presets / SPC data.
        InsulinProfile("fiasp", "Фиасп (сверхбыстрый аспарт)", "Fiasp (ultra-fast aspart)", InsulinKind.RAPID, peakMinutes = 55, durationMinutes = 360),
        InsulinProfile("aspart", "НовоРапид (аспарт)", "NovoRapid (aspart)", InsulinKind.RAPID, peakMinutes = 75, durationMinutes = 360),
        InsulinProfile("humalog", "Хумалог (лизпро)", "Humalog (lispro)", InsulinKind.RAPID, peakMinutes = 70, durationMinutes = 360),
        InsulinProfile("apidra", "Апидра (глулизин)", "Apidra (glulisine)", InsulinKind.RAPID, peakMinutes = 65, durationMinutes = 360),
        InsulinProfile("rinfast", "РинФаст (аспарт)", "RinFast (aspart)", InsulinKind.RAPID, peakMinutes = 70, durationMinutes = 360),
        // Short plain human insulins.
        InsulinProfile("actrapid", "Актрапид НМ (человеческий короткий)", "Actrapid HM (human short)", InsulinKind.SHORT, peakMinutes = 150, durationMinutes = 480),
        InsulinProfile("rinsulin-r", "Ринсулин Р (человеческий короткий)", "Rinsulin R (human short)", InsulinKind.SHORT, peakMinutes = 150, durationMinutes = 480),
        InsulinProfile("rosinsulin-r", "Росинсулин Р (человеческий короткий)", "Rosinsulin R (human short)", InsulinKind.SHORT, peakMinutes = 150, durationMinutes = 480),
        // NPH intermediates.
        InsulinProfile("nph", "Протафан / Хумулин НПХ", "Protaphane / Humulin NPH", InsulinKind.INTERMEDIATE, peakMinutes = 300, durationMinutes = 960),
        InsulinProfile("rinsulin-nph", "Ринсулин НПХ", "Rinsulin NPH", InsulinKind.INTERMEDIATE, peakMinutes = 300, durationMinutes = 960),
        // Long basals.
        InsulinProfile("lantus", "Лантус (гларгин U100)", "Lantus (glargine U100)", InsulinKind.LONG, peakMinutes = 300, durationMinutes = 1440),
        InsulinProfile("toujeo", "Туджео (гларгин U300)", "Toujeo (glargine U300)", InsulinKind.LONG, peakMinutes = 420, durationMinutes = 1920),
        InsulinProfile("levemir", "Левемир (детемир)", "Levemir (detemir)", InsulinKind.LONG, peakMinutes = 300, durationMinutes = 1200),
        InsulinProfile("tresiba", "Тресиба (деглудек)", "Tresiba (degludec)", InsulinKind.LONG, peakMinutes = 540, durationMinutes = 2520),
    )

    private val byId = all.associateBy { it.id }

    fun byId(id: String): InsulinProfile? = byId[id]

    /** Display name in the given language (owner request 2026-11-26). */
    fun displayName(id: String, english: Boolean): String =
        byId[id]?.let { if (english) it.nameEn else it.name } ?: id

    /** Stable color index for a profile (same insulin = same color on the chart). */
    fun colorIndex(id: String): Int = all.indexOfFirst { it.id == id }.let { if (it < 0) 0 else it }

    /** Bolus (rapid + short) or basal (NPH + long) selection lists for Настройки. */
    fun bolusOptions(): List<InsulinProfile> = all.filter { it.kind.bolus }
    fun basalOptions(): List<InsulinProfile> = all.filter { !it.kind.bolus }
}

/**
 * dm61 exponential curves for a single profile; pure math, minutes in, fractions out.
 */
object InsulinAction {

    /** Fraction of total effect remaining at [minutesSinceInjection] (0..1, IOB). */
    fun iobRemaining(profile: InsulinProfile, minutesSinceInjection: Double): Double {
        val t = minutesSinceInjection - profile.delayMinutes
        val d = profile.durationMinutes.toDouble()
        if (t <= 0) return 1.0
        if (t >= d) return 0.0
        val c = curve(profile)
        return 1.0 - c.s * (1 - c.a) *
            ((t * t / (c.tau * d * (1 - c.a)) - t / c.tau - 1) * exp(-t / c.tau) + 1)
    }

    /**
     * Glucose-lowering activity at [minutesSinceInjection], in units of insulin per hour
     * per unit dosed (0 outside delay..delay+duration). This is the curve drawn on the
     * chart; its maximum sits at the profile's declared peak.
     */
    fun activityPerHour(profile: InsulinProfile, minutesSinceInjection: Double): Double {
        val t = minutesSinceInjection - profile.delayMinutes
        val d = profile.durationMinutes.toDouble()
        if (t <= 0 || t >= d) return 0.0
        val c = curve(profile)
        // −dIOB/dt = S · (t/τ²) · e^(−t/τ) · ((2τ − t)/D + 1 − a)
        val perMinute = c.s * (t / (c.tau * c.tau)) * exp(-t / c.tau) *
            ((2 * c.tau - t) / d + 1 - c.a)
        return perMinute * 60.0
    }

    /** Insulin still on board at [minutesSinceInjection], in units, for a dose of [units]. */
    fun unitsOnBoard(profile: InsulinProfile, minutesSinceInjection: Double, units: Double): Double =
        iobRemaining(profile, minutesSinceInjection) * units

    private class Curve(val tau: Double, val a: Double, val s: Double)

    private fun curve(profile: InsulinProfile): Curve {
        val p = profile.peakMinutes.toDouble()
        val d = profile.durationMinutes.toDouble()
        val tau = p * (1 - p / d) / (1 - 2 * p / d)
        val a = 2 * tau / d
        val s = 1.0 / (1 - a + (1 + a) * exp(-d / tau))
        return Curve(tau, a, s)
    }
}

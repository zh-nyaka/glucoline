package org.universalcgm.core.model

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Canonical representation: every glucose value is stored as mg/dL in a [Double].
 * mmol/L is derived with [MG_DL_PER_MMOL_L] (molar mass of glucose 180.182 g/mol / 10).
 */
object GlucoseConversion {
    const val MG_DL_PER_MMOL_L: Double = 18.0182

    fun mmolToMgDl(mmol: Double): Double = mmol * MG_DL_PER_MMOL_L

    fun mgDlToMmol(mgDl: Double): Double = mgDl / MG_DL_PER_MMOL_L
}

enum class GlucoseUnit(val displayDecimals: Int) {
    MMOL_L(1),
    MG_DL(0),
    ;

    fun fromMgDl(mgDl: Double): Double = when (this) {
        MMOL_L -> GlucoseConversion.mgDlToMmol(mgDl)
        MG_DL -> mgDl
    }

    fun toMgDl(value: Double): Double = when (this) {
        MMOL_L -> GlucoseConversion.mmolToMgDl(value)
        MG_DL -> value
    }

    /** Value rounded half-up to the precision shown in the UI and exports. */
    fun displayValue(mgDl: Double): BigDecimal =
        BigDecimal.valueOf(fromMgDl(mgDl)).setScale(displayDecimals, RoundingMode.HALF_UP)
}

/**
 * Plausibility bounds for manually entered meter values (1.0–35.0 mmol/L).
 * Typical meters report 1.1–33.3 mmol/L; values outside this window are almost
 * certainly typos. These are input-validation bounds, not clinical thresholds.
 */
object GlucoseBounds {
    const val MIN_MMOL_L: Double = 1.0
    const val MAX_MMOL_L: Double = 35.0
    val MIN_MG_DL: Double = GlucoseConversion.mmolToMgDl(MIN_MMOL_L)
    val MAX_MG_DL: Double = GlucoseConversion.mmolToMgDl(MAX_MMOL_L)

    fun contains(mgDl: Double): Boolean = mgDl.isFinite() && mgDl >= MIN_MG_DL - EPS && mgDl <= MAX_MG_DL + EPS

    private const val EPS = 0.05
}

sealed interface GlucoseParseResult {
    data class Valid(val mgDl: Double) : GlucoseParseResult
    data object Empty : GlucoseParseResult
    data object NotANumber : GlucoseParseResult
    data object OutOfRange : GlucoseParseResult
}

/** Parses user input; accepts both "5,6" and "5.6". */
fun parseGlucoseInput(text: String, unit: GlucoseUnit): GlucoseParseResult {
    val normalized = text.trim().replace(',', '.')
    if (normalized.isEmpty()) return GlucoseParseResult.Empty
    if (!NUMBER.matches(normalized)) return GlucoseParseResult.NotANumber
    val value = normalized.toDoubleOrNull() ?: return GlucoseParseResult.NotANumber
    val mgDl = unit.toMgDl(value)
    return if (GlucoseBounds.contains(mgDl)) GlucoseParseResult.Valid(mgDl) else GlucoseParseResult.OutOfRange
}

private val NUMBER = Regex("""\d{1,4}(\.\d{1,2})?""")

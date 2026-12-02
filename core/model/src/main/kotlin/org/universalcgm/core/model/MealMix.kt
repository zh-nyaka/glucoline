package org.universalcgm.core.model

/**
 * One meal made of parts that absorb at different speeds (owner request 2026-12-01: «чтоб в
 * одном приёме были разные по скорости углеводы и тактика строилась с учётом всего»), plus
 * the late rise of its protein and fat.
 *
 * The forecast takes ONE meal curve, so the parts are mixed by weight: a share of each part's
 * own cumulative curve. Protein and fat become [FatProteinInsulin]'s hidden carbs on the slow
 * curve starting [FAT_PROTEIN_DELAY_MIN] after the meal — the 2–5 h tail the TD1 card describes.
 */
object MealMix {
    const val FAT_PROTEIN_DELAY_MIN = 90.0

    data class Part(val grams: Double, val curve: CarbCurve)

    /** Total grams and the weight-mixed curve; null without any grams. */
    fun combine(parts: List<Part>): Pair<Double, CarbCurve>? {
        val usable = parts.filter { it.grams > 0 }
        val total = usable.sumOf { it.grams }
        if (total <= 0) return null
        if (usable.size == 1) return total to usable.single().curve
        return total to CarbCurve { m -> usable.sumOf { it.grams * it.curve.absorbedFraction(m) } / total }
    }

    /** The protein/fat tail: [slow] shifted by [FAT_PROTEIN_DELAY_MIN]. */
    fun fatProteinCurve(slow: CarbCurve): CarbCurve = CarbCurve { m -> slow.absorbedFraction(m - FAT_PROTEIN_DELAY_MIN) }
}

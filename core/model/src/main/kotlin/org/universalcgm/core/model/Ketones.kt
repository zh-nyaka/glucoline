package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID

/**
 * A blood-ketone measurement in mmol/L (owner request 2026-11-28: «добавь возможность
 * указать кетоны и рекомендации при кетоацидозе»). Educational heuristics, not medical
 * advice — the app is not a medical device; at high values the text says to contact a
 * doctor, not what exactly to do.
 *
 * Thresholds follow the common blood-ketone scale:
 * - `< 0.6` — normal;
 * - `0.6–1.5` — slightly elevated (drink water, recheck in 2 h);
 * - `1.6–2.9` — moderate, DKA risk (correction per the user's own rules, recheck);
 * - `≥ 3.0` — high, DKA risk — urgent contact with a doctor.
 */
data class KetoneMeasurement(
    val id: UUID,
    val at: Instant,
    /** Blood ketones, mmol/L. */
    val valueMmolL: Double,
) {
    init {
        require(valueMmolL > 0 && valueMmolL.isFinite()) { "value must be positive" }
    }
}

object KetoneAdvice {

    /** Below this no banner is shown at all. */
    const val SLIGHT_MMO_L = 0.6
    const val MODERATE_MMO_L = 1.6
    const val HIGH_MMO_L = 3.0

    /** Older than this the measurement is stale → no banner, re-measure instead. */
    const val STALE_MINUTES = 12 * 60L

    /**
     * The banner text for the latest ketone measurement, or null when it is normal or
     * stale. Glucose (when fresh enough to matter) shapes the wording: high glucose +
     * ketones is the classic insulin-deficiency picture; normal glucose with ketones is
     * the rarer euglycemic DKA, which the text does not let slide either.
     */
    fun advise(
        ketonesMmolL: Double?,
        minutesSinceKetones: Long?,
        glucoseMgDl: Double?,
        english: Boolean = false,
    ): GlucoseAdvice.Advice? {
        if (ketonesMmolL == null || minutesSinceKetones == null) return null
        if (minutesSinceKetones < 0 || minutesSinceKetones > STALE_MINUTES) return null
        if (ketonesMmolL < SLIGHT_MMO_L) return null

        val k = "%.1f".format(ketonesMmolL)
        val glucoseHigh = glucoseMgDl != null && glucoseMgDl > 250.0
        val glucoseNotHigh = glucoseMgDl != null && glucoseMgDl < 180.0

        val glucoseNote = when {
            glucoseHigh -> if (english) {
                " Glucose is high — ketones grow from insulin shortage: check whether the bolus actually went in."
            } else {
                " Глюкоза высокая — кетоны растут из-за нехватки инсулина: проверьте, был ли болюс."
            }
            glucoseNotHigh -> if (english) {
                " Glucose is NOT high — euglycemic ketoacidosis exists too, treat it just as seriously."
            } else {
                " Глюкоза при этом не высокая — бывает и эугликемический кетоацидоз, относитесь так же серьёзно."
            }
            else -> ""
        }

        return when {
            ketonesMmolL >= HIGH_MMO_L -> if (english) {
                Advice(
                    "Ketones $k mmol/L — HIGH, diabetic ketoacidosis risk. Contact a doctor or emergency services NOW, especially with vomiting, abdominal pain or laboured breathing. Drink water, do NOT skip your basal insulin$glucoseNote",
                )
            } else {
                Advice(
                    "Кетоны $k ммоль/л — высокие, риск кетоацидоза. Срочно свяжитесь с врачом или вызовите скорую, особенно при рвоте, боли в животе, одышке. Пейте воду, НЕ пропускайте базальный инсулин$glucoseNote",
                )
            }
            ketonesMmolL >= MODERATE_MMO_L -> if (english) {
                Advice(
                    "Ketones $k mmol/L — moderate, ketoacidosis risk. Drink water, do not skip basal insulin, correct high glucose by your own rules, recheck ketones and glucose in 2 h. Vomiting, abdominal pain, or glucose not falling — call your doctor$glucoseNote",
                )
            } else {
                Advice(
                    "Кетоны $k ммоль/л — умеренно повышены, риск кетоацидоза. Пейте воду, не пропускайте базальный инсулин, при высокой глюкозе — коррекция по вашим правилам, перепроверьте кетоны и глюкозу через 2 ч. Рвота, боль в животе или глюкоза не падает — звоните врачу$glucoseNote",
                )
            }
            else -> if (english) {
                Advice(
                    "Ketones slightly elevated ($k mmol/L). Drink water, do not skip basal insulin, recheck in 2 h. Normal is below 0.6$glucoseNote",
                )
            } else {
                Advice(
                    "Кетоны слегка повышены ($k ммоль/л). Пейте воду, не пропускайте базальный инсулин, перепроверьте через 2 ч. Норма — ниже 0,6$glucoseNote",
                )
            }
        }
    }

    private fun Advice(text: String) = GlucoseAdvice.Advice(GlucoseAdvice.Kind.KETONES, text)
}

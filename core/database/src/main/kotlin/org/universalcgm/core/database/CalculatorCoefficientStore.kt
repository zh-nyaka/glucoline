package org.universalcgm.core.database

import android.content.Context

/**
 * The calculator's manual УК/ФЧИ (owner request 2026-11-30: «калькуляторы удобнее» — no
 * re-typing the coefficients every time). Null = not set by hand → the calculator uses
 * the estimates from the user's data. ISF is stored in mg/dL per unit.
 */
class CalculatorCoefficientStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("calculator", Context.MODE_PRIVATE)

    fun carbRatio(): Double? = prefs.getFloat(KEY_CR, -1f).takeIf { it > 0 }?.toDouble()
    fun isfMgDl(): Double? = prefs.getFloat(KEY_ISF, -1f).takeIf { it > 0 }?.toDouble()

    fun setCarbRatio(gPerUnit: Double?) = prefs.edit().apply {
        if (gPerUnit == null) remove(KEY_CR) else putFloat(KEY_CR, gPerUnit.toFloat())
    }.apply()

    fun setIsfMgDl(mgDl: Double?) = prefs.edit().apply {
        if (mgDl == null) remove(KEY_ISF) else putFloat(KEY_ISF, mgDl.toFloat())
    }.apply()

    private companion object {
        const val KEY_CR = "carb_ratio_g_per_u"
        const val KEY_ISF = "isf_mgdl_per_u"
    }
}

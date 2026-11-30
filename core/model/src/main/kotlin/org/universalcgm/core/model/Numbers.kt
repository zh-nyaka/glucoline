package org.universalcgm.core.model

/** Parses user input that may use a comma as the decimal separator ("5,6" → 5.6). */
fun String.parseDecimal(): Double? = trim().replace(',', '.').toDoubleOrNull()

/** Whole numbers without a fraction ("2"), others to one decimal ("2,5" in ru). */
fun formatAmount(v: Double): String =
    if (v == v.toInt().toDouble()) v.toInt().toString() else String.format(java.util.Locale.getDefault(), "%.1f", v)

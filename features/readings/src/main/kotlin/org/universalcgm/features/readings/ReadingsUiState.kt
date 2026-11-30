package org.universalcgm.features.readings

import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement

/**
 * The «Данные» tab's UI state: the query, the filtered measurement list, the CGM values
 * (owner request 2026-11-26), insulin doses and carb meals — one snapshot per collection
 * update, rendered by [ReadingsScreen]/[DataTabs].
 */
data class ReadingsUiState(
    val unit: GlucoseUnit = GlucoseUnit.MMOL_L,
    val query: String = "",
    val items: List<Measurement> = emptyList(),
    val totalCount: Int = 0,
    /** CGM (Bluetooth) values as a list (owner request 2026-11-26). */
    val cgm: List<Measurement> = emptyList(),
    /** Insulin injections, newest first. */
    val doses: List<org.universalcgm.core.model.InsulinDose> = emptyList(),
    /** Carb meals, newest first. */
    val meals: List<org.universalcgm.core.model.CarbMeal> = emptyList(),
)


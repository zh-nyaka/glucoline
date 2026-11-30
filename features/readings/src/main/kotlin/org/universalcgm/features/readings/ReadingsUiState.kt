package org.universalcgm.features.readings

import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement

/**
 * The «Журнал» page's UI state: the query, the filtered measurement list, the CGM values,
 * insulin doses, carb meals and workouts — one snapshot per collection update, turned
 * into the feed by [Journal.entries] and rendered by [ReadingsScreen].
 */
data class ReadingsUiState(
    val unit: GlucoseUnit = GlucoseUnit.MMOL_L,
    val query: String = "",
    val items: List<Measurement> = emptyList(),
    val totalCount: Int = 0,
    /** CGM (Bluetooth) values — the meal-editor's carb-ratio estimate reads them. */
    val cgm: List<Measurement> = emptyList(),
    /** Finger-stick (and demo) readings, unfiltered — the «Все» feed (owner 2026-11-30). */
    val manual: List<Measurement> = emptyList(),
    /** Insulin injections, newest first. */
    val doses: List<org.universalcgm.core.model.InsulinDose> = emptyList(),
    /** Carb meals, newest first. */
    val meals: List<org.universalcgm.core.model.CarbMeal> = emptyList(),
    /** Workouts, newest first (owner request 2026-11-30). */
    val workouts: List<org.universalcgm.core.model.Workout> = emptyList(),
)


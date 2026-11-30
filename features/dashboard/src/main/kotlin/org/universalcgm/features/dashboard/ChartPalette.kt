package org.universalcgm.features.dashboard

import androidx.compose.ui.graphics.Color
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.ui.TreatmentColors

/**
 * The action-curve palettes, indexed by [org.universalcgm.core.charts.ActivityCurve.colorIndex]
 * (insulin = catalog index, carbs = speed index). Owner request 2026-11-30: short insulins
 * red, long blue, carbs amber/lime/olive — see [TreatmentColors].
 */
internal val InsulinCurveColors: List<Color> = InsulinCatalog.all.map(TreatmentColors::insulin)

internal val CarbCurveColors: List<Color> = CarbKind.entries.map(TreatmentColors::carbs)

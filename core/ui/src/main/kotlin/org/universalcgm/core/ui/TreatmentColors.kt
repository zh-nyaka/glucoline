package org.universalcgm.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinProfile

/**
 * One color language for treatments (owner request 2026-11-30):
 * - short-acting insulins (rapid analogs + human short) — the RED family;
 * - long-acting insulins (NPH + basal analogs) — the BLUE family;
 * - carbs — amber → lime → olive by speed, never red or blue, and away from the
 *   teal glucose line. Fast = amber, medium = lime, slow = olive.
 */
object TreatmentColors {
    private val shortInsulin = listOf(
        Color(0xFFD32F2F), Color(0xFFC2185B), Color(0xFFE64A19), Color(0xFFB71C1C),
        Color(0xFFEC407A), Color(0xFFE57373), Color(0xFF880E4F), Color(0xFFFF5252),
    )
    private val longInsulin = listOf(
        Color(0xFF1E88E5), Color(0xFF3949AB), Color(0xFF0288D1), Color(0xFF1565C0),
        Color(0xFF5C6BC0), Color(0xFF64B5F6),
    )

    /** Insulin color: red family for bolus kinds, blue for basal; shades vary per insulin. */
    fun insulin(profile: InsulinProfile): Color {
        val sameFamily = InsulinCatalog.all.filter { it.kind.bolus == profile.kind.bolus }
        val i = sameFamily.indexOfFirst { it.id == profile.id }.coerceAtLeast(0)
        val palette = if (profile.kind.bolus) shortInsulin else longInsulin
        return palette[i % palette.size]
    }

    /** By catalog index (the chart curves' colorIndex). */
    fun insulinAt(catalogIndex: Int): Color =
        InsulinCatalog.all.getOrNull(catalogIndex)?.let(::insulin) ?: shortInsulin.first()

    fun carbs(kind: CarbKind): Color = when (kind) {
        CarbKind.FAST -> Color(0xFFFFA000)
        CarbKind.MEDIUM -> Color(0xFFAFB42B)
        CarbKind.SLOW -> Color(0xFF558B2F)
    }
}

/** A small filled circle — the carb-speed / insulin-family marker in lists and legends. */
@Composable
fun ColorDot(color: Color, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    Box(modifier.size(size).background(color, CircleShape))
}

/** [dot] быстрые ~25 мин — one carb speed with its value. */
@Composable
fun CarbKindChip(kind: CarbKind, text: String, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        ColorDot(TreatmentColors.carbs(kind))
        Text(text, style = MaterialTheme.typography.labelMedium)
    }
}

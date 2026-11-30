package org.universalcgm.features.settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.ui.CheckboxRow
import org.universalcgm.core.ui.unitLabel
import kotlin.math.roundToInt

/**
 * The glucose chart's Y-axis top in the chosen unit (owner request 2026-11-30: «высота
 * графика в ммоль/л и в мг/дл»). «Автоматически» = 14 mmol/L / 250 mg/dL; otherwise a
 * slider (8–30 mmol/L by 1, or 140–540 mg/dL by 20), stored in mg/dL, saved on release.
 */
@Composable
internal fun ChartTopSection(state: SettingsUiState, viewModel: SettingsViewModel) {
    val unit = state.settings.unit
    val scale = ChartTopScale.of(unit)
    val stored = state.settings.chartTopMgDl
    var value by remember(stored, unit) { mutableStateOf(scale.fromMgDl(stored ?: scale.defaultMgDl)) }

    Section(stringResource(R.string.chart_top_title))
    CheckboxRow(
        checked = stored == null,
        label = stringResource(R.string.chart_top_auto),
        onCheckedChange = { auto -> viewModel.setChartTop(if (auto) null else scale.toMgDl(value)) },
    )
    if (stored != null) {
        Text(
            stringResource(R.string.chart_top_value, scale.format(value), unitLabel(unit)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = value,
            onValueChange = { value = scale.snap(it) },
            onValueChangeFinished = { viewModel.setChartTop(scale.toMgDl(value)) },
            valueRange = scale.min..scale.max,
            steps = scale.steps,
        )
    }
    Text(stringResource(R.string.chart_top_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Slider geometry for one unit; values are in that unit. */
internal data class ChartTopScale(val unit: GlucoseUnit, val min: Float, val max: Float, val step: Float) {
    val steps: Int get() = ((max - min) / step).roundToInt() - 1
    val defaultMgDl: Double get() = if (unit == GlucoseUnit.MMOL_L) unit.toMgDl(14.0) else 250.0

    fun snap(v: Float): Float = (min + ((v - min) / step).roundToInt() * step).coerceIn(min, max)
    fun fromMgDl(mgDl: Double): Float = snap(unit.fromMgDl(mgDl).toFloat())
    fun toMgDl(v: Float): Double = unit.toMgDl(v.toDouble())
    fun format(v: Float): String = v.roundToInt().toString()

    companion object {
        fun of(unit: GlucoseUnit) = when (unit) {
            GlucoseUnit.MMOL_L -> ChartTopScale(unit, 8f, 30f, 1f)
            GlucoseUnit.MG_DL -> ChartTopScale(unit, 140f, 540f, 20f)
        }
    }
}

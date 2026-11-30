package org.universalcgm.features.health

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.universalcgm.core.model.BolusCalculator
import org.universalcgm.core.model.FatProteinInsulin
import org.universalcgm.core.model.GlucoseConversion
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.TimeOfDaySegments
import org.universalcgm.core.model.parseDecimal
import org.universalcgm.core.ui.GlucoseFormat
import java.time.LocalTime

/**
 * The «Калькулятор» inputs and the doses derived from them (owner 2026-11-27). The
 * УК/ФЧИ fields ARE the coefficients: manual entry wins; «Рассчитать по данным»
 * refills them from the selected segment's medians and the cycle factors.
 */
@Stable
internal class CalculatorState(private val vm: HealthViewModel, initialSegment: Int) {
    var segmentIndex by mutableStateOf(initialSegment)
    var carbsText by mutableStateOf("")
    var dropText by mutableStateOf("")
    var proteinText by mutableStateOf("")
    var fatText by mutableStateOf("")
    var ratioText by mutableStateOf(vm.chartCarbRatio?.let(::formatRatio) ?: "")
    var isfText by mutableStateOf(vm.chartIsf?.let(::formatIsf) ?: "")

    val hasEstimates: Boolean get() = vm.chartCarbRatio != null || vm.chartIsf != null
    val segmentIsf: TimeOfDaySegments.SegmentMedian? get() = vm.isfBySegment.getOrNull(segmentIndex)
    val segmentCarbRatio: TimeOfDaySegments.SegmentMedian? get() = vm.carbRatioBySegment.getOrNull(segmentIndex)

    val carbRatio: Double get() = ratioText.parseDecimal() ?: vm.chartCarbRatio ?: 0.0

    // The ФЧИ field is mmol/L/U — convert to the mg/dL/U the calculator consumes.
    // (Bug fix: the field used to be ignored in favour of the estimate.)
    val isfMgDl: Double get() = isfText.parseDecimal()?.let(GlucoseConversion::mmolToMgDl) ?: vm.chartIsf ?: 0.0

    val foodDose: BolusCalculator.Result?
        get() {
            val carbs = carbsText.parseDecimal()?.takeIf { it > 0 } ?: return null
            if (carbRatio <= 0) return null
            return BolusCalculator.calculate(
                carbsGrams = carbs,
                glucoseMgDl = vm.latestGlucoseMgDl,
                carbRatioGPerUnit = carbRatio,
                isfMgDlPerUnit = isfMgDl,
                trendMgDlPerMin = vm.latestTrend,
            )
        }

    val correctionUnits: Double?
        get() {
            val drop = dropText.parseDecimal()?.takeIf { it > 0 } ?: return null
            return if (isfMgDl > 0) BolusCalculator.correctionUnits(drop, isfMgDl) else null
        }

    val fatProtein: FatProteinInsulin.Dosing?
        get() = FatProteinInsulin.compute(proteinText.parseDecimal() ?: 0.0, fatText.parseDecimal() ?: 0.0, carbRatio)

    /** The SELECTED segment's medians (fallback: overall), then the cycle-day factors on top. */
    fun fillFromData() {
        val cr = segmentCarbRatio?.median ?: vm.chartCarbRatio
        val isf = segmentIsf?.median ?: vm.chartIsf
        cr?.let { ratioText = formatRatio(it * vm.cycle.carbRatioFactor()) }
        isf?.let { isfText = formatIsf(it * vm.cycle.isfFactor()) }
    }

    private companion object {
        fun formatRatio(gPerUnit: Double) = "%.1f".format(gPerUnit)
        fun formatIsf(mgDl: Double) = GlucoseFormat.value(mgDl, GlucoseUnit.MMOL_L)
    }
}

/** Coefficients differ by time of day: the segment starts on the CURRENT one. */
@Composable
internal fun rememberCalculatorState(vm: HealthViewModel): CalculatorState = remember(vm) {
    val hour = LocalTime.now().hour
    val current = TimeOfDaySegments.SEGMENTS.indexOfFirst { hour >= it.startHour && hour < it.endHour }
    CalculatorState(vm, current.coerceAtLeast(0))
}

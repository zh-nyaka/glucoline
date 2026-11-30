package org.universalcgm.features.health

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.universalcgm.core.model.BolusCalculator
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.FatProteinInsulin
import org.universalcgm.core.model.GlucoseConversion
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.TimeOfDaySegments
import org.universalcgm.core.model.parseDecimal
import java.time.LocalTime

/** The three calculations, one at a time (owner request 2026-11-30). */
enum class CalcMode { FOOD, CORRECTION, FAT_PROTEIN }

/** A correction: how far to drop, the dose before/after insulin on board. */
data class CorrectionResult(
    val dropMgDl: Double,
    /** True when the drop was taken from current glucose − target (no manual override). */
    val automatic: Boolean,
    val rawUnits: Double,
    val iobUnits: Double,
    val units: Double,
)

/**
 * The calculator inputs and the doses derived from them. The УК/ФЧИ fields ARE the
 * coefficients: typed values are remembered across visits ([CalculatorViewModel.coefficients]);
 * «Рассчитать по данным» switches back to the estimates for the chosen time of day.
 */
@Stable
internal class CalculatorState(private val vm: CalculatorViewModel, initialSegment: Int) {
    var mode by mutableStateOf(CalcMode.FOOD)
    var segmentIndex by mutableStateOf(initialSegment)
    var carbsText by mutableStateOf("")
    var carbKind by mutableStateOf(CarbKind.MEDIUM)
    /** Manual «снизить на» in the display unit; blank = current glucose − target. */
    var dropText by mutableStateOf("")
    var proteinText by mutableStateOf("")
    var fatText by mutableStateOf("")
    var editingCoefficients by mutableStateOf(false)

    private val storedRatio = vm.coefficients?.carbRatio()
    private val storedIsf = vm.coefficients?.isfMgDl()

    /** False once the user typed a coefficient — it then wins over the estimates. */
    var fromData by mutableStateOf(storedRatio == null && storedIsf == null)
        private set
    var ratioText by mutableStateOf(storedRatio?.let(::formatRatio) ?: "")
        private set
    /** ФЧИ in mg/dL per unit; [isfText] is the same value as typed, in the display unit. */
    var isfMgDlValue by mutableStateOf(storedIsf)
        private set
    var isfText by mutableStateOf("")
        private set

    fun carbRatio(est: CalculatorEstimates): Double = ratioText.parseDecimal() ?: est.carbRatio ?: 0.0
    fun isfMgDl(est: CalculatorEstimates): Double = isfMgDlValue ?: est.isfMgDl ?: 0.0

    /** Re-renders the ФЧИ field when the display unit is known or changes. */
    fun syncIsfText(unit: GlucoseUnit) {
        isfText = isfMgDlValue?.let { formatIsf(it, unit) } ?: ""
    }

    fun editRatio(text: String) {
        ratioText = text
        fromData = false
        vm.coefficients?.setCarbRatio(text.parseDecimal()?.takeIf { it > 0 })
    }

    fun editIsf(text: String, unit: GlucoseUnit) {
        val mg = text.parseDecimal()?.takeIf { it > 0 }?.let(unit::toMgDl)
        isfText = text
        isfMgDlValue = mg
        fromData = false
        vm.coefficients?.setIsfMgDl(mg)
    }

    /** The SELECTED segment's medians (fallback: overall), then the cycle-day factors on top. */
    fun fillFromData(est: CalculatorEstimates, unit: GlucoseUnit) {
        val cr = est.carbRatioBySegment.getOrNull(segmentIndex)?.median ?: est.carbRatio
        val isf = est.isfBySegment.getOrNull(segmentIndex)?.median ?: est.isfMgDl
        ratioText = cr?.let { formatRatio(it * vm.cycle.carbRatioFactor()) } ?: ""
        isfMgDlValue = isf?.let { it * vm.cycle.isfFactor() }
        syncIsfText(unit)
        fromData = true
        vm.coefficients?.setCarbRatio(null)
        vm.coefficients?.setIsfMgDl(null)
    }

    fun foodDose(now: CalculatorNow, est: CalculatorEstimates, english: Boolean): BolusCalculator.Result? {
        val carbs = carbsText.parseDecimal()?.takeIf { it > 0 } ?: return null
        val cr = carbRatio(est).takeIf { it > 0 } ?: return null
        return BolusCalculator.calculate(
            carbsGrams = carbs,
            glucoseMgDl = now.freshGlucoseMgDl,
            carbRatioGPerUnit = cr,
            isfMgDlPerUnit = isfMgDl(est),
            targetMgDl = now.targetMgDl,
            trendMgDlPerMin = now.trendMgDlPerMin,
            english = english,
            carbKind = carbKind,
            insulin = vm.bolusInsulin,
            iobUnits = now.iobUnits,
        )
    }

    fun correction(now: CalculatorNow, est: CalculatorEstimates): CorrectionResult? {
        val isf = isfMgDl(est).takeIf { it > 0 } ?: return null
        val manual = dropText.parseDecimal()?.takeIf { it > 0 }?.let(now.unit::toMgDl)
        val auto = now.freshGlucoseMgDl?.let { it - now.targetMgDl }?.takeIf { it > 0 }
        val drop = manual ?: auto ?: return null
        val raw = BolusCalculator.correctionUnits(GlucoseConversion.mgDlToMmol(drop), isf)
        val units = BolusCalculator.correctionUnits(GlucoseConversion.mgDlToMmol(drop), isf, now.iobUnits)
        return CorrectionResult(drop, manual == null, raw, now.iobUnits, units)
    }

    fun fatProtein(est: CalculatorEstimates): FatProteinInsulin.Dosing? =
        FatProteinInsulin.compute(proteinText.parseDecimal() ?: 0.0, fatText.parseDecimal() ?: 0.0, carbRatio(est))

    fun insulinName(english: Boolean): String? = vm.bolusInsulin?.let { if (english) it.nameEn else it.name }

    companion object {
        fun formatRatio(gPerUnit: Double) = "%.1f".format(gPerUnit)
        fun formatIsf(mgDl: Double, unit: GlucoseUnit): String =
            if (unit == GlucoseUnit.MMOL_L) "%.1f".format(unit.fromMgDl(mgDl)) else "%.0f".format(mgDl)
    }
}

/** Coefficients differ by time of day: the segment starts on the CURRENT one. */
@Composable
internal fun rememberCalculatorState(vm: CalculatorViewModel): CalculatorState = remember(vm) {
    val hour = LocalTime.now().hour
    val current = TimeOfDaySegments.SEGMENTS.indexOfFirst { hour >= it.startHour && hour < it.endHour }
    CalculatorState(vm, current.coerceAtLeast(0))
}

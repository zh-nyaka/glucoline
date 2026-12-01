package org.universalcgm.features.health

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CorrectionAdvisor
import org.universalcgm.core.model.FatProteinInsulin
import org.universalcgm.core.model.FoodResponseAnalyzer
import org.universalcgm.core.model.GlucoseBands
import org.universalcgm.core.model.GlucoseCoefficients
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.MyFood
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.TimeOfDaySegments
import org.universalcgm.core.model.parseDecimal
import org.universalcgm.core.model.RecentCarbs
import java.time.LocalTime
import kotlin.math.roundToInt
import java.util.UUID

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
    /**
     * The prediction behind [units] when the drop is automatic (owner request 2026-12-01:
     * the same «добавлять или нет» as the dashboard); null for a typed drop.
     */
    val forecast: CorrectionAdvisor.Decision? = null,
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
    /** The «Моя еда» dish the carbs came from; null = typed by hand. */
    var selectedFoodId by mutableStateOf<UUID?>(null)

    /** Typed per-band factors (× on УК and ФЧИ), [GlucoseBands.BANDS] order; blank = from data. */
    val bandTexts = mutableStateListOf<String>().apply {
        GlucoseBands.BANDS.indices.forEach { add(vm.coefficients?.bandFactor(it)?.let(::formatFactor) ?: "") }
    }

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

    fun editBand(band: Int, text: String) {
        bandTexts[band] = text
        vm.coefficients?.setBandFactor(band, text.parseDecimal()?.takeIf { it in MIN_BAND_FACTOR..MAX_BAND_FACTOR })
    }

    /**
     * УК/ФЧИ as functions of glucose: the base values times each band's factor — typed,
     * else from the data (separately for УК and ФЧИ), else 1.
     */
    fun coefficients(est: CalculatorEstimates): GlucoseCoefficients {
        val typed = bandTexts.map { it.parseDecimal()?.takeIf { f -> f in MIN_BAND_FACTOR..MAX_BAND_FACTOR } }
        return GlucoseCoefficients(
            carbRatio = carbRatio(est),
            isfMgDl = isfMgDl(est),
            crFactors = GlucoseBands.BANDS.indices.map { typed[it] ?: est.crBands.getOrNull(it)?.factor ?: 1.0 },
            isfFactors = GlucoseBands.BANDS.indices.map { typed[it] ?: est.isfBands.getOrNull(it)?.factor ?: 1.0 },
        )
    }

    /** Picks a dish: its usual portion and speed fill the fields (tap again to clear). */
    fun selectFood(food: MyFood?) {
        selectedFoodId = food?.id
        if (food != null) {
            carbsText = formatAmount(food.carbsGrams)
            carbKind = food.kind
        }
    }

    /** The meal dose + strategy, or null until carbs and УК are there. */
    fun mealPlan(
        now: CalculatorNow,
        est: CalculatorEstimates,
        dish: FoodResponseAnalyzer.Response?,
        dishes: List<FoodResponseAnalyzer.Response> = emptyList(),
    ): MealPlan? {
        val carbs = carbsText.parseDecimal()?.takeIf { it > 0 } ?: return null
        if (carbRatio(est) <= 0 || isfMgDl(est) <= 0) return null
        return MealPlanning.plan(
            carbs, carbKind, dish?.takeIf { it.food.id == selectedFoodId }, withDishes(now, est, dishes),
            coefficients(est), vm.bolusInsulin, est.drift, est.factors,
        )
    }

    /** Recent meals of measured dishes on their own curves and strength (owner 2026-12-01). */
    /**
     * The «now» every forecast starts from, personalised: boluses on the owner's own insulin
     * timing, meals on their dishes' curves or the learned class timing and strength.
     */
    private fun withDishes(now: CalculatorNow, est: CalculatorEstimates, dishes: List<FoodResponseAnalyzer.Response>): CalculatorNow {
        val f = est.factors
        if (f.isIdentity && dishes.isEmpty()) return now
        return now.copy(
            recentInsulin = f.events(now.recentInsulin),
            recentCarbs = if (now.recentMeals.isEmpty()) now.recentCarbs
            else RecentCarbs.events(now.recentMeals, now.at, dishes, coefficients(est), now.freshGlucoseMgDl, f::carb, f::carbCurve),
        )
    }

    /**
     * A typed «снизить на»: ФЧИ integrated band by band through the glucose it passes
     * ([GlucoseCoefficients.correctionUnits]), minus IOB. Empty = to the target by the
     * PREDICTION ([CorrectionAdvisor], owner 2026-12-01): boluses on board, meals still
     * absorbing and the basal's drift, settled value → target; the plain formula stays
     * as [CorrectionResult.rawUnits] for reference.
     */
    fun correction(
        now: CalculatorNow,
        est: CalculatorEstimates,
        dishes: List<FoodResponseAnalyzer.Response> = emptyList(),
    ): CorrectionResult? {
        val isf = isfMgDl(est).takeIf { it > 0 } ?: return null
        val manual = dropText.parseDecimal()?.takeIf { it > 0 }?.let(now.unit::toMgDl)
        val glucose = now.freshGlucoseMgDl
        if (manual != null) {
            val units = if (glucose != null) coefficients(est).correctionUnits(glucose, glucose - manual) else manual / isf
            return CorrectionResult(manual, false, roundHalf(units), now.iobUnits, roundHalf(units - now.iobUnits))
        }
        glucose ?: return null
        val coefficients = coefficients(est)
        val forecast = forecastToTarget(now, est, dishes) ?: return null
        val drop = (glucose - now.targetMgDl).coerceAtLeast(0.0)
        if (drop <= 0 && forecast is CorrectionAdvisor.Decision.Enough) return null
        val raw = roundHalf(coefficients.correctionUnits(glucose, now.targetMgDl))
        val units = (forecast as? CorrectionAdvisor.Decision.Add)?.units ?: 0.0
        return CorrectionResult(drop, true, raw, now.iobUnits, units, forecast)
    }

    /**
     * The prediction-based dose to the target from the current state (boluses on board,
     * meals still absorbing on their dishes' curves, the basal's drift) — the «Коррекция»
     * and the re-count of a plan's next shot use the same one. Null without fresh glucose.
     */
    fun forecastToTarget(
        now: CalculatorNow,
        est: CalculatorEstimates,
        dishes: List<FoodResponseAnalyzer.Response> = emptyList(),
    ): CorrectionAdvisor.Decision? {
        val glucose = now.freshGlucoseMgDl ?: return null
        if (isfMgDl(est) <= 0 || carbRatio(est) <= 0) return null
        return CorrectionAdvisor.decide(
            CorrectionAdvisor.Input(
                startMgDl = glucose,
                trendMgDlPerMin = now.trendMgDlPerMin,
                onBoard = withDishes(now, est, dishes).recentInsulin,
                recentCarbs = withDishes(now, est, dishes).recentCarbs,
                // The learned corrections bend the forecast (owner 2026-12-01).
                coefficients = est.factors.applyTo(coefficients(est)),
                insulin = est.factors.profile(vm.bolusInsulin ?: InsulinCatalog.byId("aspart")!!),
                lowMgDl = now.targetLowMgDl,
                // Asked for explicitly: correct down to the target, not just into the range.
                highMgDl = now.targetMgDl,
                targetMgDl = now.targetMgDl,
                drift = est.drift,
                now = now.at,
            ),
        )
    }

    /**
     * Where glucose is heading with what is already injected and eaten, no new dose (owner
     * request 2026-12-01) — 5-min points for [CALC_FORECAST_MIN]; null without fresh glucose
     * or coefficients.
     */
    fun forecastCurve(
        now: CalculatorNow,
        est: CalculatorEstimates,
        dishes: List<FoodResponseAnalyzer.Response> = emptyList(),
    ): List<org.universalcgm.core.model.GlucosePoint>? {
        val glucose = now.freshGlucoseMgDl ?: return null
        if (isfMgDl(est) <= 0 || carbRatio(est) <= 0) return null
        val start = withDishes(now, est, dishes)
        return org.universalcgm.core.model.GlucosePredictor.predict(
            glucose, now.trendMgDlPerMin, start.recentInsulin, start.recentCarbs,
            est.factors.applyTo(coefficients(est)), CALC_FORECAST_MIN, est.drift, now.at,
        )
    }

    /** A dish's usual portion as a full strategy — the dish card's plan (owner 2026-12-01). */
    fun dishPlan(
        dish: FoodResponseAnalyzer.Response,
        now: CalculatorNow,
        est: CalculatorEstimates,
        dishes: List<FoodResponseAnalyzer.Response>,
    ): MealPlan? {
        if (carbRatio(est) <= 0 || isfMgDl(est) <= 0) return null
        val food = dish.food
        return MealPlanning.plan(
            food.carbsGrams, food.kind, dish.takeIf { it.risePerGramMgDl != null }, withDishes(now, est, dishes),
            coefficients(est), vm.bolusInsulin, est.drift, est.factors,
        )
    }

    fun fatProtein(est: CalculatorEstimates): FatProteinInsulin.Dosing? =
        FatProteinInsulin.compute(proteinText.parseDecimal() ?: 0.0, fatText.parseDecimal() ?: 0.0, carbRatio(est))

    fun insulinName(english: Boolean): String? = vm.bolusInsulin?.let { if (english) it.nameEn else it.name }

    companion object {
        private fun roundHalf(units: Double): Double = (units.coerceAtLeast(0.0) * 2).roundToInt() / 2.0
        const val MIN_BAND_FACTOR = 0.3
        const val CALC_FORECAST_MIN = 120
        const val MAX_BAND_FACTOR = 2.0
        fun formatFactor(f: Double) = "%.2f".format(f)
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

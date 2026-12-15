package org.universalcgm.features.health

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CarbMeal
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
enum class CalcMode { FOOD, CORRECTION }

/**
 * One part of the meal being entered (owner request 2026-12-01: «в одном приёме разные по
 * скорости углеводы»): carbs and their speed, or a «Моя еда» dish.
 */
@Stable
internal class MealPartState(
    carbs: String = "",
    kind: CarbKind = CarbKind.MEDIUM,
    foodId: UUID? = null,
    byLabel: Boolean = false,
) {
    var carbsText by mutableStateOf(carbs)
    var kind by mutableStateOf(kind)
    /** The «Моя еда» dish this part is; null = typed by hand. */
    var foodId by mutableStateOf(foodId)

    /**
     * Carbs from the label (owner request 2026-12-02: «указать количество на 100 г и вес»):
     * [per100Text] g of carbs per 100 g × [weightText] g eaten.
     */
    var byLabel by mutableStateOf(byLabel)
        private set
    var per100Text by mutableStateOf("")
    var weightText by mutableStateOf("")
    /** Protein and fat per 100 g from the same label — optional, the weight is shared. */
    var proteinPer100Text by mutableStateOf("")
    var fatPer100Text by mutableStateOf("")

    /** Carbs + protein + fat per 100 g over 100 g is not a food label. */
    val per100Invalid: Boolean
        get() = listOf(per100Text, proteinPer100Text, fatPer100Text).sumOf { it.parseDecimal() ?: 0.0 } > 100.0

    private fun fromLabel(per100: String): Double {
        if (!byLabel || per100Invalid) return 0.0
        val p = per100.parseDecimal()?.takeIf { it > 0 } ?: return 0.0
        val w = weightText.parseDecimal()?.takeIf { it > 0 } ?: return 0.0
        return p * w / 100.0
    }

    /** Protein / fat of this part from its label, g (0 outside label mode). */
    fun proteinGrams(): Double = fromLabel(proteinPer100Text)
    fun fatGrams(): Double = fromLabel(fatPer100Text)

    /** The part's carbs, g; null when not (fully) entered. */
    fun carbsGrams(): Double? = if (byLabel) {
        val per100 = per100Text.parseDecimal()?.takeIf { it > 0 && !per100Invalid }
        val weight = weightText.parseDecimal()?.takeIf { it > 0 }
        if (per100 == null || weight == null) null else per100 * weight / 100.0
    } else {
        carbsText.parseDecimal()?.takeIf { it > 0 }
    }

    val isBlank: Boolean
        get() = if (byLabel) per100Text.isBlank() && weightText.isBlank() else carbsText.isBlank()

    /**
     * Switches the entry; going back to grams keeps the counted carbs (and [CalculatorState.switchPart]
     * moves the label's protein & fat into the meal's fields) — nothing is lost.
     */
    fun switchToLabel(on: Boolean) {
        if (on == byLabel) return
        if (!on) {
            carbsGrams()?.let { carbsText = formatAmount(roundTenth(it)) }
            proteinPer100Text = ""
            fatPer100Text = ""
        }
        byLabel = on
    }

    fun clear() {
        carbsText = ""
        per100Text = ""
        weightText = ""
        proteinPer100Text = ""
        fatPer100Text = ""
        foodId = null
    }
}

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
    /** The meal's parts — at least one (owner request 2026-12-01). */
    val parts = mutableStateListOf(MealPartState())
    /** Manual «снизить на» in the display unit; blank = current glucose − target. */
    var dropText by mutableStateOf("")
    /** Protein and fat of the whole meal, g — their late rise joins the strategy. */
    var proteinText by mutableStateOf("")
    var fatText by mutableStateOf("")
    var editingCoefficients by mutableStateOf(false)

    // The first part, for the single-part callers (and the tests).
    var carbsText: String
        get() = parts.first().carbsText
        set(v) { parts.first().carbsText = v }
    var carbKind: CarbKind
        get() = parts.first().kind
        set(v) { parts.first().kind = v }
    val selectedFoodId: UUID? get() = parts.first().foodId

    /** A new part opens the way the last hand-typed one is entered (grams or label). */
    fun addPart() {
        parts += MealPartState(byLabel = parts.lastOrNull { it.foodId == null }?.byLabel ?: false)
    }

    fun removePart(part: MealPartState) {
        if (parts.size > 1) parts.remove(part) else part.clear()
    }

    /** Label ↔ grams for one part; the label's protein & fat move into the meal's fields. */
    fun switchPart(part: MealPartState, toLabel: Boolean) {
        if (!toLabel) addGrams(part.proteinGrams(), part.fatGrams())
        part.switchToLabel(toLabel)
    }

    /** The meal's protein and fat, g: the typed fields + every part's label. */
    fun proteinGrams(): Double = (proteinText.parseDecimal() ?: 0.0) + parts.sumOf { it.proteinGrams() }
    fun fatGrams(): Double = (fatText.parseDecimal() ?: 0.0) + parts.sumOf { it.fatGrams() }

    /** What the inputs are right now — the key the background plan is recomputed on. */
    fun mealKey(): List<Any?> =
        parts.map { listOf(it.carbsGrams(), it.kind, it.foodId) } + listOf(proteinGrams(), fatGrams())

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

    /** «В калькулятор» from a dish card: the meal becomes just that dish. */
    fun selectFood(food: MyFood?) {
        parts.clear()
        parts += if (food == null) MealPartState() else MealPartState(formatAmount(food.carbsGrams), food.kind, food.id)
        proteinText = food?.proteinGrams?.takeIf { it > 0 }?.let(::formatAmount) ?: ""
        fatText = food?.fatGrams?.takeIf { it > 0 }?.let(::formatAmount) ?: ""
    }

    /**
     * A dish chip in the food section: adds the dish as one more part (its usual portion and
     * its protein & fat), or removes it when it is already there.
     */
    fun toggleFood(food: MyFood) {
        val existing = parts.firstOrNull { it.foodId == food.id }
        if (existing != null) {
            removePart(existing)
            addGrams(-food.proteinGrams, -food.fatGrams)
            return
        }
        val empty = parts.firstOrNull { it.isBlank && it.foodId == null }
        val part = MealPartState(formatAmount(food.carbsGrams), food.kind, food.id)
        if (empty != null) parts[parts.indexOf(empty)] = part else parts += part
        addGrams(food.proteinGrams, food.fatGrams)
    }

    private fun addGrams(protein: Double, fat: Double) {
        fun add(text: String, g: Double) = ((text.parseDecimal() ?: 0.0) + g).takeIf { it > 0.05 }?.let(::formatAmount) ?: ""
        proteinText = add(proteinText, protein)
        fatText = add(fatText, fat)
    }

    /**
     * The meal dose + strategy over ALL parts and the protein & fat (owner request
     * 2026-12-01), or null until there are carbs and УК/ФЧИ.
     */
    fun mealPlan(
        now: CalculatorNow,
        est: CalculatorEstimates,
        dishes: List<FoodResponseAnalyzer.Response> = emptyList(),
    ): MealPlan? {
        val meal = parts.mapNotNull { p ->
            val carbs = p.carbsGrams() ?: return@mapNotNull null
            MealPart(carbs, p.kind, p.foodId?.let { id -> dishes.firstOrNull { it.food.id == id } })
        }
        if (meal.isEmpty()) return null
        if (carbRatio(est) <= 0 || isfMgDl(est) <= 0) return null
        return MealPlanning.plan(
            meal, proteinGrams(), fatGrams(), withDishes(now, est, dishes),
            coefficients(est), vm.bolusInsulin, est.drift, est.factors, doseStep = vm.doseStep,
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
            return CorrectionResult(manual, false, roundStep(units), now.iobUnits, roundStep(units - now.iobUnits))
        }
        glucose ?: return null
        val coefficients = coefficients(est)
        val forecast = forecastToTarget(now, est, dishes) ?: return null
        val drop = (glucose - now.targetMgDl).coerceAtLeast(0.0)
        if (drop <= 0 && forecast is CorrectionAdvisor.Decision.Enough) return null
        val raw = roundStep(coefficients.correctionUnits(glucose, now.targetMgDl))
        val units = (forecast as? CorrectionAdvisor.Decision.Add)?.units ?: 0.0
        return CorrectionResult(drop, true, raw, now.iobUnits, units, forecast)
    }

    private fun roundStep(units: Double): Double = org.universalcgm.core.model.DoseStep.round(units, vm.doseStep)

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
                doseStep = vm.doseStep,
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

    /**
     * Starts the calculator's meal as a plan (owner request 2026-12-01): the first shot and
     * every part are recorded — the protein & fat on the first part — and the later shots
     * get reminders. False without a strategy or a chosen bolus insulin.
     *
     * Owner request 2026-12-15: [eatAt] shifts the whole plan — the meal at that time,
     * the first shot back by the wait, later shots at their offsets from it. Null = now.
     */
    fun startPlan(plan: MealPlan, english: Boolean, eatAt: java.time.Instant? = null): Boolean {
        val strategy = plan.strategy ?: return false
        val insulin = vm.bolusInsulin ?: return false
        val protein = proteinGrams()
        val fat = fatGrams()
        val title = plan.parts.joinToString(" + ") { it.dish?.food?.name ?: "${formatAmount(it.carbsGrams)} г" }
        vm.planRunner.start(title, strategy.plan, insulin, english, eatAt) { at ->
            plan.parts.mapIndexed { i, p ->
                CarbMeal(
                    UUID.randomUUID(), at, p.carbsGrams, p.kind, p.dish?.food?.name,
                    proteinGrams = if (i == 0) protein else 0.0, fatGrams = if (i == 0) fat else 0.0,
                )
            }
        }
        return true
    }

    /**
     * «Записать еду и укол в журнал» (owner request 2026-12-15: «записал и еду и инсулин
     * с нужным интервалом»): the meal at [eatAt] (or now), the total dose back by the
     * wait — plain journal entries, no plan, no reminders.
     */
    fun recordMealAndInsulin(plan: MealPlan, eatAt: java.time.Instant? = null) {
        val at = eatAt ?: vm.clockNow()
        val protein = proteinGrams()
        val fat = fatGrams()
        vm.recordMeals(
            plan.parts.mapIndexed { i, p ->
                CarbMeal(
                    UUID.randomUUID(), at, p.carbsGrams, p.kind, p.dish?.food?.name,
                    proteinGrams = if (i == 0) protein else 0.0, fatGrams = if (i == 0) fat else 0.0,
                )
            },
        )
        // The insulin: the total dose, timed back from the meal by the strategy's wait.
        val strategy = plan.strategy
        val insulin = vm.bolusInsulin
        if (strategy != null && insulin != null) {
            val total = strategy.plan.totalUnits
            if (total > 0) {
                val shotAt = at.minusSeconds(strategy.plan.mealOffsetMinutes * 60L)
                vm.recordDose(insulin.id, total, shotAt)
            }
        }
        recordedKey = mealKey()
    }

    /** The meal last written to the journal from this form ([mealKey]) — the button then says «записано». */
    var recordedKey by mutableStateOf<List<Any?>?>(null)
        private set

    /**
     * «Записать еду в журнал» (owner request 2026-12-02): every part, protein & fat on
     * the first — without starting a plan (the shot is recorded on its own).
     * Owner request 2026-12-15: the eating time can be set (not just "now").
     */
    fun recordMeal(plan: MealPlan, eatAt: java.time.Instant? = null) {
        val at = eatAt ?: vm.clockNow()
        val protein = proteinGrams()
        val fat = fatGrams()
        vm.recordMeals(
            plan.parts.mapIndexed { i, p ->
                CarbMeal(
                    UUID.randomUUID(), at, p.carbsGrams, p.kind, p.dish?.food?.name,
                    proteinGrams = if (i == 0) protein else 0.0, fatGrams = if (i == 0) fat else 0.0,
                )
            },
        )
        recordedKey = mealKey()
    }

    val mealRecorded: Boolean get() = recordedKey != null && recordedKey == mealKey()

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
            coefficients(est), vm.bolusInsulin, est.drift, est.factors, food.proteinGrams, food.fatGrams, vm.doseStep,
        )
    }

    /** A plan is already running — a second one is not started on top. */
    val activePlanRunning: Boolean get() = vm.activePlan.value != null

    fun insulinName(english: Boolean): String? = vm.bolusInsulin?.let { if (english) it.nameEn else it.name }

    companion object {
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

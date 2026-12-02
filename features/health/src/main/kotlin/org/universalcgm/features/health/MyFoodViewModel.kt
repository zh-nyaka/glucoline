package org.universalcgm.features.health

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.universalcgm.core.database.CalculatorCoefficientStore
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.MyFoodRepository
import org.universalcgm.core.database.WorkoutRepository
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.FoodResponseAnalyzer
import org.universalcgm.core.model.GlucoseBands
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MyFood
import org.universalcgm.core.model.PersonalModel
import org.universalcgm.core.model.Workout
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** «Моя еда» for the UI: every dish with what its measurements say, and whether ФЧИ is known. */
data class MyFoodState(
    val foods: List<FoodResponseAnalyzer.Response> = emptyList(),
    /** False without any ФЧИ (typed or from data): the insulin can't be separated from the food. */
    val hasIsf: Boolean = true,
    /** The ФЧИ the measurements were separated with, mg/dL/U (base, before band factors). */
    val isfMgDl: Double? = null,
)

/**
 * «Моя еда» (owner request 2026-11-30): habitual dishes, their measurements and the curve
 * each one really produces. A measurement is just a meal recorded under the dish's name;
 * [FoodResponseAnalyzer] separates the dish's effect from the usual dose using ФЧИ — the
 * typed one when set, else the estimate from the data — times its glucose-band factor.
 */
class MyFoodViewModel(
    private val foodRepo: MyFoodRepository?,
    private val mealRepo: CarbMealRepository?,
    doseRepo: InsulinDoseRepository?,
    measureRepo: MeasurementRepository?,
    private val coefficients: CalculatorCoefficientStore?,
    private val clock: Clock,
    /** Workouts are kept out of the basal-drift analysis (owner 2026-12-01). */
    workoutRepo: WorkoutRepository? = null,
) : ViewModel() {
    private val workouts: Flow<List<Workout>> = workoutRepo?.observeAll() ?: flowOf(emptyList())
    private val foods: Flow<List<MyFood>> = foodRepo?.observeAll() ?: flowOf(emptyList())
    private val meals: Flow<List<CarbMeal>> = mealRepo?.observeAll() ?: flowOf(emptyList())
    private val doses: Flow<List<InsulinDose>> = doseRepo?.observeAll() ?: flowOf(emptyList())
    private val glucose: Flow<List<Measurement>> = measureRepo?.observeAll() ?: flowOf(emptyList())

    val state: StateFlow<MyFoodState> = combine(foods, meals, doses, glucose, workouts) { f, m, d, g, w ->
        analyze(f, m, d, g, coefficients?.isfMgDl(), (0 until GlucoseBands.BANDS.size).map { coefficients?.bandFactor(it) }, clock.instant(), w)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MyFoodState())

    fun save(food: MyFood, previousName: String? = null) = viewModelScope.launch { foodRepo?.save(food, previousName) }

    fun delete(id: UUID) = viewModelScope.launch { foodRepo?.delete(id) }

    /** «Ем сейчас»: records [grams] of the dish now — the meal IS the measurement. */
    fun eatNow(food: MyFood, grams: Double = food.carbsGrams) =
        viewModelScope.launch { mealRepo?.save(food.toMeal(clock.instant(), grams)) }

    companion object {
        fun analyze(
            foods: List<MyFood>,
            meals: List<CarbMeal>,
            doses: List<InsulinDose>,
            glucose: List<Measurement>,
            typedIsf: Double?,
            manualBandFactors: List<Double?>,
            now: Instant,
            workouts: List<Workout> = emptyList(),
        ): MyFoodState {
            // The basal's drift comes out of the dish's effect and of the ФЧИ estimate (owner 2026-12-01).
            val model = PersonalModel.learn(glucose, meals, doses, workouts, ZoneId.systemDefault(), now)
            // The usual dishes first (owner request 2026-12-02) — the tab and the calculator chips.
            @Suppress("NAME_SHADOWING")
            val foods = org.universalcgm.core.model.DishOrder.sort(foods, { it }, meals, now)
            val isf = typedIsf ?: model.isfMgDl
                ?: return MyFoodState(foods.map { FoodResponseAnalyzer.analyze(it, meals, doses, glucose, { 0.0 }, now).copy(risePerGramMgDl = null, curve = null) }, hasIsf = false)
            val isfAt = { mgDl: Double ->
                val band = GlucoseBands.indexOf(mgDl)
                isf * (manualBandFactors.getOrNull(band) ?: model.isfBands.getOrNull(band)?.factor ?: 1.0)
            }
            return MyFoodState(foods.map { FoodResponseAnalyzer.analyze(it, meals, doses, glucose, isfAt, now, model.drift, model.forecastFactors::profile) }, isfMgDl = isf)
        }
    }
}

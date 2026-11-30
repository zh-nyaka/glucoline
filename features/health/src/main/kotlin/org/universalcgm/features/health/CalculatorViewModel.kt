package org.universalcgm.features.health

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import org.universalcgm.core.database.CalculatorCoefficientStore
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.CycleStore
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.InsulinSelectionStore
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.CarbRatioEstimator
import org.universalcgm.core.model.CoefficientEstimates
import org.universalcgm.core.model.DawnPhenomenon
import org.universalcgm.core.model.GlucoseTrend
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.InsulinAction
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.InsulinProfile
import org.universalcgm.core.model.InsulinSensitivityEstimator
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.TimeOfDaySegments
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Coefficients estimated from the user's own data (recomputed when the data changes). */
data class CalculatorEstimates(
    /** Correction-test median ISF, else the 1800 rule; mg/dL per unit. */
    val isfMgDl: Double? = null,
    /** Meal-analysis carb ratio, g/U. */
    val carbRatio: Double? = null,
    val isfBySegment: List<TimeOfDaySegments.SegmentMedian> = emptyList(),
    val carbRatioBySegment: List<TimeOfDaySegments.SegmentMedian> = emptyList(),
    val dawn: DawnPhenomenon.Result? = null,
)

/** What is true right now: glucose, its trend and age, insulin on board, target and unit. */
data class CalculatorNow(
    val glucoseMgDl: Double? = null,
    val glucoseAgeMinutes: Long? = null,
    val trendMgDlPerMin: Double? = null,
    /** Bolus insulin still acting, units. */
    val iobUnits: Double = 0.0,
    val unit: GlucoseUnit = GlucoseUnit.MMOL_L,
    val targetLowMgDl: Double = 70.0,
    val targetHighMgDl: Double = 180.0,
) {
    /** The calculator aims at the middle of the target range. */
    val targetMgDl: Double get() = (targetLowMgDl + targetHighMgDl) / 2
    /** Glucose older than 15 min is not used for a dose. */
    val freshGlucoseMgDl: Double? get() = glucoseMgDl?.takeIf { (glucoseAgeMinutes ?: Long.MAX_VALUE) <= 15 }
}

/**
 * The «Калькулятор» page (owner request 2026-11-30: its own bottom-nav page, «удобнее»).
 * Unlike the old Здоровье tab it is LIVE: glucose and insulin-on-board refresh every
 * minute and with every new record, because the page is opened right before a dose.
 */
class CalculatorViewModel(
    doseRepo: InsulinDoseRepository?,
    mealRepo: CarbMealRepository?,
    measureRepo: MeasurementRepository?,
    settings: SettingsRepository?,
    private val clock: Clock,
    cycleStore: CycleStore? = null,
    private val insulinSelection: InsulinSelectionStore? = null,
    val coefficients: CalculatorCoefficientStore? = null,
    tickMillis: Long = 60_000,
) : ViewModel() {
    private val doses: Flow<List<InsulinDose>> = doseRepo?.observeAll() ?: flowOf(emptyList())
    private val meals: Flow<List<CarbMeal>> = mealRepo?.observeAll() ?: flowOf(emptyList())
    private val glucose: Flow<List<Measurement>> = measureRepo?.observeAll() ?: flowOf(emptyList())
    private val ticks: Flow<Instant> = flow {
        while (true) {
            emit(clock.instant())
            delay(tickMillis)
        }
    }

    val estimates: StateFlow<CalculatorEstimates> = combine(doses, meals, glucose) { d, m, g ->
        estimate(d, m, g, clock.instant())
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalculatorEstimates())

    val now: StateFlow<CalculatorNow> = combine(
        doses, glucose, settings?.settings ?: flowOf(null), ticks,
    ) { d, g, s, t ->
        val cgm = g.filter { it.sourceType == MeasurementSource.CGM }.sortedBy { it.measuredAt }
        val latest = cgm.lastOrNull()
        CalculatorNow(
            glucoseMgDl = latest?.valueMgDl,
            glucoseAgeMinutes = latest?.let { Duration.between(it.measuredAt, t).toMinutes() },
            trendMgDlPerMin = GlucoseTrend.rateOf(cgm),
            iobUnits = bolusOnBoard(d, t),
            unit = s?.unit ?: GlucoseUnit.MMOL_L,
            targetLowMgDl = s?.targetLowMgDl ?: 70.0,
            targetHighMgDl = s?.targetHighMgDl ?: 180.0,
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalculatorNow())

    /** Cycle day, the on/off switch and the phase factors (owner request 2026-11-27). */
    val cycle = HealthCycle(cycleStore, clock)

    /** The bolus insulin chosen in Настройки; null = not chosen (a rapid analog is assumed). */
    val bolusInsulin: InsulinProfile?
        get() = insulinSelection?.bolusId()?.let(InsulinCatalog::byId)

    companion object {
        fun bolusOnBoard(doses: List<InsulinDose>, at: Instant): Double = doses.sumOf { d ->
            val profile = InsulinCatalog.byId(d.profileId)?.takeIf { it.kind.bolus } ?: return@sumOf 0.0
            val minutes = Duration.between(d.injectedAt, at).toMinutes().toDouble()
            if (minutes < 0) 0.0 else InsulinAction.unitsOnBoard(profile, minutes, d.units)
        }

        fun estimate(doses: List<InsulinDose>, meals: List<CarbMeal>, glucose: List<Measurement>, now: Instant): CalculatorEstimates {
            val zone = ZoneId.systemDefault()
            val sensitivity = InsulinSensitivityEstimator.estimate(doses, meals, glucose, now)
            val isf = sensitivity.medianIsfMgDl ?: CoefficientEstimates.isf1800(doses, now)
            val crEvents = isf?.let { CarbRatioEstimator.estimate(meals, doses, glucose, it, now)?.events }.orEmpty()
            return CalculatorEstimates(
                isfMgDl = isf,
                carbRatio = CoefficientEstimates.carbRatio(doses, meals, glucose, now, isf),
                isfBySegment = TimeOfDaySegments.medianBySegment(sensitivity.events, { it.dose.injectedAt }, { it.isfMgDl }, zone),
                carbRatioBySegment = TimeOfDaySegments.medianBySegment(crEvents, { it.meal.eatenAt }, { it.carbRatio }, zone),
                dawn = DawnPhenomenon.detect(glucose, meals, doses, zone, now),
            )
        }
    }
}

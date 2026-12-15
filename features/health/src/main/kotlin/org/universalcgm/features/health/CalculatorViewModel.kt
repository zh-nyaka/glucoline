package org.universalcgm.features.health

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import org.universalcgm.core.database.ActivePlanStore
import org.universalcgm.core.database.CalculatorCoefficientStore
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.CycleStore
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.InsulinSelectionStore
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.database.WorkoutRepository
import org.universalcgm.core.database.calculatorTargetMgDl
import org.universalcgm.core.model.ActivePlan
import org.universalcgm.core.model.BasalDriftRate
import org.universalcgm.core.model.CarbEvent
import org.universalcgm.core.model.GlucoseBands
import org.universalcgm.core.model.InsulinEvent
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.DawnPhenomenon
import org.universalcgm.core.model.GlucoseTrend
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.InsulinAction
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.InsulinProfile
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.ForecastLearning
import org.universalcgm.core.model.MeterRecalibration
import org.universalcgm.core.model.PersonalModel
import org.universalcgm.core.model.RecentCarbs
import org.universalcgm.core.model.SensorAgreement
import org.universalcgm.core.model.TimeOfDaySegments
import org.universalcgm.core.model.Workout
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
    /** Per-glucose-band factors from the same events, [GlucoseBands.BANDS] order. */
    val isfBands: List<GlucoseBands.BandFactor> = emptyList(),
    val crBands: List<GlucoseBands.BandFactor> = emptyList(),
    /** The basal's own drift — the strategy's prediction carries it (owner 2026-12-01). */
    val drift: BasalDriftRate = BasalDriftRate.NONE,
    /** The forecast's backtest and learned corrections (owner 2026-12-01). */
    val forecast: ForecastLearning.Result? = null,
) {
    val factors: ForecastLearning.Factors get() = forecast?.factors ?: ForecastLearning.Factors()
}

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
    /** The calculator's aim — Настройки → Диабет → цель; by default the range middle. */
    val targetMgDl: Double = (targetLowMgDl + targetHighMgDl) / 2,
    /** Boluses still acting and meals still absorbing, relative to now — the prediction's starting state. */
    val recentInsulin: List<InsulinEvent> = emptyList(),
    val recentCarbs: List<CarbEvent> = emptyList(),
    /** The meals behind [recentCarbs] — re-read on a measured dish's own curve when «Моя еда» knows it. */
    val recentMeals: List<CarbMeal> = emptyList(),
    /** Wall-clock time of this state — the basal drift depends on the time of day. */
    val at: Instant = Instant.EPOCH,
    /** The newest meter-vs-sensor check (owner 2026-12-01); null without a recent meter value. */
    val sensorCheck: SensorAgreement.Check? = null,
) {
    /** Glucose older than 15 min is not used for a dose. */
    val freshGlucoseMgDl: Double? get() = glucoseMgDl?.takeIf { (glucoseAgeMinutes ?: Long.MAX_VALUE) <= 15 }
}

/**
 * The «Калькулятор» page (owner request 2026-11-30: its own bottom-nav page, «удобнее»).
 * Unlike the old Здоровье tab it is LIVE: glucose and insulin-on-board refresh every
 * minute and with every new record, because the page is opened right before a dose.
 */
class CalculatorViewModel(
    private val doseRepo: InsulinDoseRepository?,
    private val mealRepo: CarbMealRepository?,
    measureRepo: MeasurementRepository?,
    settings: SettingsRepository?,
    private val clock: Clock,
    cycleStore: CycleStore? = null,
    private val insulinSelection: InsulinSelectionStore? = null,
    val coefficients: CalculatorCoefficientStore? = null,
    tickMillis: Long = 60_000,
    /** Workouts are kept out of the basal-drift analysis (owner 2026-12-01). */
    workoutRepo: WorkoutRepository? = null,
    /** A dish strategy being carried out and its reminders (owner 2026-12-01). */
    planStore: ActivePlanStore? = null,
    reminders: PlanReminders? = null,
    /** The forecast & advice log (owner request 2026-12-02). */
    private val adviceLog: org.universalcgm.core.database.AdviceLogStore? = null,
) : ViewModel() {
    val planRunner = MealPlanRunner(planStore, reminders, doseRepo, mealRepo, viewModelScope, clock, adviceLog)

    fun clockNow(): Instant = clock.instant()

    /** «Записать еду в журнал» from the calculator (owner request 2026-12-02). */
    fun recordMeals(meals: List<CarbMeal>) {
        viewModelScope.launch { meals.forEach { mealRepo?.save(it) } }
    }

    /** Records an insulin dose from the calculator (owner 2026-12-15: meal + shot together). */
    fun recordDose(insulinId: String, units: Double, at: java.time.Instant) {
        viewModelScope.launch { doseRepo?.save(InsulinDose(java.util.UUID.randomUUID(), at, insulinId, units)) }
    }
    private val workouts: Flow<List<Workout>> = workoutRepo?.observeAll() ?: flowOf(emptyList())
    private val doses: Flow<List<InsulinDose>> = doseRepo?.observeAll() ?: flowOf(emptyList())
    private val meals: Flow<List<CarbMeal>> = mealRepo?.observeAll() ?: flowOf(emptyList())
    private val glucose: Flow<List<Measurement>> = measureRepo?.observeAll() ?: flowOf(emptyList())
    private val ticks: Flow<Instant> = flow {
        while (true) {
            emit(clock.instant())
            delay(tickMillis)
        }
    }

    /** The logged forecasts against the CGM that followed (owner request 2026-12-02). */
    val audit: StateFlow<List<org.universalcgm.core.model.ForecastAudit.Row>> = combine(
        adviceLog?.version ?: flowOf(0), glucose,
    ) { _, g -> org.universalcgm.core.model.ForecastAudit.evaluate(adviceLog?.all().orEmpty(), g) }
        .flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val estimates: StateFlow<CalculatorEstimates> = combine(doses, meals, glucose, workouts) { d, m, g, w ->
        estimate(
            d, m, g, clock.instant(), w,
            typedIsfMgDl = coefficients?.isfMgDl(),
            typedCarbRatio = coefficients?.carbRatio(),
            typedBandFactors = GlucoseBands.BANDS.indices.map { coefficients?.bandFactor(it) },
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalculatorEstimates())

    val now: StateFlow<CalculatorNow> = combine(
        doses, glucose, settings?.settings ?: flowOf(null), ticks, meals,
    ) { d, raw, s, ticked, m ->
        // A new record between ticks counts from the real now, not the last tick.
        val t = maxOf(ticked, clock.instant())
        // The meter is the truth (owner 2026-12-01): the dose starts from the recalibrated CGM.
        val g = MeterRecalibration.apply(raw)
        val cgm = g.filter { it.sourceType == MeasurementSource.CGM && it.usableForAnalysis }.sortedBy { it.measuredAt }
        val latest = cgm.lastOrNull()
        CalculatorNow(
            glucoseMgDl = latest?.valueMgDl,
            glucoseAgeMinutes = latest?.let { Duration.between(it.measuredAt, t).toMinutes() },
            trendMgDlPerMin = GlucoseTrend.rateOf(cgm),
            iobUnits = bolusOnBoard(d, t),
            unit = s?.unit ?: GlucoseUnit.MMOL_L,
            targetLowMgDl = s?.targetLowMgDl ?: 70.0,
            targetHighMgDl = s?.targetHighMgDl ?: 180.0,
            targetMgDl = s?.calculatorTargetMgDl ?: 125.0,
            recentInsulin = recentInsulin(d, t),
            recentCarbs = RecentCarbs.events(m, t),
            recentMeals = m.filter { Duration.between(it.eatenAt, t).toMinutes() in -RecentCarbs.AHEAD_MIN..RecentCarbs.HOURS * 60 },
            at = t,
            sensorCheck = SensorAgreement.latest(g, t),
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalculatorNow())

    /** Cycle day, the on/off switch and the phase factors (owner request 2026-11-27). */
    val cycle = HealthCycle(cycleStore, clock)

    /** The current plan; dropped by [MealPlanRunner.refresh] once it has run out. */
    val activePlan: StateFlow<ActivePlan?> get() = planRunner.plan

    /** The bolus insulin chosen in Настройки; null = not chosen (a rapid analog is assumed). */
    val bolusInsulin: InsulinProfile?
        get() = insulinSelection?.bolusId()?.let(InsulinCatalog::byId)

    /** The pen's step, U — every advised dose is a whole number of them. */
    val doseStep: Double
        get() = insulinSelection?.doseStep() ?: org.universalcgm.core.model.DoseStep.DEFAULT

    companion object {
        fun bolusOnBoard(doses: List<InsulinDose>, at: Instant): Double = doses.sumOf { d ->
            val profile = InsulinCatalog.byId(d.profileId)?.takeIf { it.kind.bolus } ?: return@sumOf 0.0
            val minutes = Duration.between(d.injectedAt, at).toMinutes().toDouble()
            if (minutes < 0) 0.0 else InsulinAction.unitsOnBoard(profile, minutes, d.units)
        }

        fun estimate(
            doses: List<InsulinDose>,
            meals: List<CarbMeal>,
            glucose: List<Measurement>,
            now: Instant,
            workouts: List<Workout> = emptyList(),
            typedIsfMgDl: Double? = null,
            typedCarbRatio: Double? = null,
            typedBandFactors: List<Double?> = emptyList(),
        ): CalculatorEstimates {
            val zone = ZoneId.systemDefault()
            val model = PersonalModel.learn(glucose, meals, doses, workouts, zone, now, typedIsfMgDl, typedCarbRatio, typedBandFactors)
            val crEvents = model.carbRatioEstimate?.events.orEmpty()
            return CalculatorEstimates(
                isfMgDl = model.isfMgDl,
                carbRatio = model.carbRatio,
                isfBySegment = TimeOfDaySegments.medianBySegment(model.sensitivity.events, { it.dose.injectedAt }, { it.isfMgDl }, zone),
                carbRatioBySegment = TimeOfDaySegments.medianBySegment(crEvents, { it.meal.eatenAt }, { it.carbRatio }, zone),
                dawn = DawnPhenomenon.detect(glucose, meals, doses, zone, now),
                isfBands = model.isfBands,
                crBands = model.crBands,
                drift = model.drift,
                forecast = model.forecast,
            )
        }

        /** Boluses of the last [RECENT_INSULIN_H] h as prediction events (negative offsets). */
        fun recentInsulin(doses: List<InsulinDose>, at: Instant): List<InsulinEvent> = doses.mapNotNull { d ->
            val profile = InsulinCatalog.byId(d.profileId)?.takeIf { it.kind.bolus } ?: return@mapNotNull null
            val minutes = Duration.between(d.injectedAt, at).toMinutes()
            if (minutes < 0 || minutes > RECENT_INSULIN_H * 60) null else InsulinEvent(-minutes.toDouble(), d.units, profile)
        }

        private const val RECENT_INSULIN_H = 8
    }
}

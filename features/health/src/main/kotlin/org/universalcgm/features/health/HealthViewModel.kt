package org.universalcgm.features.health
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.CycleStore
import org.universalcgm.core.database.HealthEntryRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.snapshotBlocking
import org.universalcgm.core.model.BasalRateTest
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.CoefficientEstimates
import org.universalcgm.core.model.DawnPhenomenon
import org.universalcgm.core.model.GlucoseTrend
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.CarbRatioEstimator
import org.universalcgm.core.model.InsulinSensitivityEstimator
import org.universalcgm.core.model.HealthEntry
import org.universalcgm.core.model.HealthMetric
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.TimeOfDaySegments
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import java.util.UUID

/**
 * The «Здоровье» tab (owner restructure 2026-11-27): three sub-tabs with full names —
 * Показатели здоровья (complication ratings + BMI), Калькулятор инсулина (dose + the
 * УК/ФЧИ it consumes, manual or estimated from the curve), Базальный тест.
 *
 * Everything analysis-related lives here; «Данные» stays pure data entry.
 */
class HealthViewModel(
    private val healthRepo: HealthEntryRepository,
    private val clock: Clock,
    private val doseRepo: InsulinDoseRepository? = null,
    private val mealRepo: CarbMealRepository? = null,
    private val measureRepo: MeasurementRepository? = null,
    /** The cycle-day source for the phase factors (owner request 2026-11-27). */
    private val cycleStore: CycleStore? = null,
) : ViewModel() {
    private val basalSession = HealthBasalSession(
        glucose = { latestGlucoseMgDl },
        trend = { latestTrend },
        doses = { doses },
        meals = { meals },
        cgm = { cgm },
        clock = clock,
    )

    // Observed data for the estimators and calculator — read once at ViewModel
    // creation, which is sufficient for the calculator.
    val doses: List<InsulinDose> by lazy { doseRepo?.observeAll()?.snapshotBlocking(READ_TIMEOUT_MS) ?: emptyList() }
    val meals: List<CarbMeal> by lazy { mealRepo?.observeAll()?.snapshotBlocking(READ_TIMEOUT_MS) ?: emptyList() }
    val cgm: List<Measurement> by lazy { measureRepo?.observeAll()?.snapshotBlocking(READ_TIMEOUT_MS) ?: emptyList() }

    val entries: StateFlow<List<HealthEntry>> = healthRepo.observeAll()
        .map { it.sortedByDescending { e -> e.at } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun latestFor(metricId: String): HealthEntry? =
        entries.value.firstOrNull { it.metricId == metricId }

    fun isDue(metric: HealthMetric): Boolean {
        val latest = latestFor(metric.id) ?: return true
        val monthsSince = Duration.between(latest.at, clock.instant()).toDays() / 30
        return monthsSince >= metric.checkIntervalMonths
    }

    fun save(metricId: String, score: Int, numericValue: Double? = null, unit: String? = null) {
        viewModelScope.launch {
            healthRepo.save(HealthEntry(UUID.randomUUID(), metricId, clock.instant(), score, numericValue, unit))
        }
    }

    fun delete(id: UUID) {
        viewModelScope.launch { healthRepo.delete(id) }
    }

    fun entriesFor(metricId: String): List<HealthEntry> =
        entries.value.filter { it.metricId == metricId }.sortedByDescending { it.at }

    // ------------------------------------------------ Coefficients & calculator

    private val sensitivity by lazy { InsulinSensitivityEstimator.estimate(doses, meals, cgm, clock.instant()) }

    /**
     * Data-driven ISF (mg/dL/U), owner request 2026-11-27: the correction-test median
     * from the user's own curve when there is one, else the 1800/TDD rule.
     */
    val chartIsf: Double? by lazy { sensitivity.medianIsfMgDl ?: autoIsf }

    /** 1800/TDD rule, mg/dL/U. */
    val autoIsf: Double? by lazy { CoefficientEstimates.isf1800(doses, clock.instant()) }

    /** Data-driven carb ratio (g/U) from the meal analysis, using [chartIsf]. */
    val chartCarbRatio: Double? by lazy { CoefficientEstimates.carbRatio(doses, meals, cgm, clock.instant(), chartIsf) }

    // ------------------------------------------------ Time of day / cycle / dawn (owner 2026-11-27)

    /** ISF per 6-hour segment (correction-test medians; null median = no usable events). */
    val isfBySegment: List<TimeOfDaySegments.SegmentMedian> by lazy {
        val zone = ZoneId.systemDefault()
        TimeOfDaySegments.medianBySegment(sensitivity.events, { it.dose.injectedAt }, { it.isfMgDl }, zone)
    }

    /** Carb ratio per 6-hour segment (meal-analysis medians). */
    val carbRatioBySegment: List<TimeOfDaySegments.SegmentMedian> by lazy {
        val zone = ZoneId.systemDefault()
        val isf = chartIsf ?: return@lazy emptyList()
        val events = CarbRatioEstimator.estimate(meals, doses, cgm, isf, clock.instant())?.events
            ?: return@lazy emptyList()
        TimeOfDaySegments.medianBySegment(events, { it.meal.eatenAt }, { it.carbRatio }, zone)
    }

    /** Dawn-phenomenon detection over the last 30 nights (fasted 03→08 rises). */
    val dawn: DawnPhenomenon.Result by lazy {
        DawnPhenomenon.detect(
            cgm, meals, doses, ZoneId.systemDefault(), clock.instant(),
        )
    }

    /** Cycle day, the on/off switch and the phase factors (owner request 2026-11-27). */
    val cycle = HealthCycle(cycleStore, clock)

    /** Latest CGM glucose, mg/dL. */
    val latestGlucoseMgDl: Double? =
        cgm.filter { it.sourceType == MeasurementSource.CGM }.maxByOrNull { it.measuredAt }?.valueMgDl

    /** CGM trend from the last two points 3-15 min apart. */
    val latestTrend: Double? by lazy {
        GlucoseTrend.rateOf(cgm.filter { it.sourceType == MeasurementSource.CGM }.sortedBy { it.measuredAt })
    }

    // ------------------------------------------------ Basal test (delegated)

    val basalTestStart get() = basalSession.startAt

    fun basalTestPreconditions(): List<String> = basalSession.preconditions()

    fun startBasalTest(): Boolean = basalSession.start()

    fun stopBasalTest(): BasalRateTest.Result? = basalSession.stop()

    fun cancelBasalTest() = basalSession.cancel()

    private companion object {
        const val READ_TIMEOUT_MS = 1000L
    }
}

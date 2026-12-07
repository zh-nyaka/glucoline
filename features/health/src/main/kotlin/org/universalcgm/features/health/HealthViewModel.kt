package org.universalcgm.features.health
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.universalcgm.core.database.CalculatorCoefficientStore
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.HealthEntryRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.KetoneRepository
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.WorkoutRepository
import org.universalcgm.core.database.snapshotBlocking
import org.universalcgm.core.model.BasalDrift
import org.universalcgm.core.model.BasalRateTest
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.DawnPhenomenon
import org.universalcgm.core.model.GlucoseTrend
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.KetoneAdvice
import org.universalcgm.core.model.KetoneMeasurement
import org.universalcgm.core.model.HealthEntry
import org.universalcgm.core.model.HealthMetric
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.PersonalModel
import org.universalcgm.core.model.Workout
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The «Здоровье» page (owner restructure 2026-11-30): Показатели (complication ratings
 * + BMI), Кетоны, Базальный тест. The dose calculator has its own page now
 * ([CalculatorViewModel]); «Журнал» stays pure data.
 */
class HealthViewModel(
    private val healthRepo: HealthEntryRepository,
    private val clock: Clock,
    private val doseRepo: InsulinDoseRepository? = null,
    private val mealRepo: CarbMealRepository? = null,
    private val measureRepo: MeasurementRepository? = null,
    /** Blood-ketone measurements for the «Кетоны» tab (owner request 2026-11-30). */
    private val ketoneRepo: KetoneRepository? = null,
    /** Workouts are excluded from the basal-drift analysis (raised sensitivity). */
    private val workoutRepo: WorkoutRepository? = null,
    /** The saved ISF, if the owner set one in the calculator; else estimated from the data. */
    private val coefficients: CalculatorCoefficientStore? = null,
    /** The target range for «Советы» (owner request 2026-12-02). */
    private val settings: org.universalcgm.core.database.SettingsRepository? = null,
) : ViewModel() {
    private val basalSession = HealthBasalSession(
        glucose = { latestGlucoseMgDl },
        trend = { latestTrend },
        doses = { doses },
        meals = { meals },
        cgm = { cgm },
        clock = clock,
    )

    // Observed data for the basal test — read once at ViewModel creation.
    val doses: List<InsulinDose> by lazy { doseRepo?.observeAll()?.snapshotBlocking(READ_TIMEOUT_MS) ?: emptyList() }
    val meals: List<CarbMeal> by lazy { mealRepo?.observeAll()?.snapshotBlocking(READ_TIMEOUT_MS) ?: emptyList() }
    val cgm: List<Measurement> by lazy { measureRepo?.observeAll()?.snapshotBlocking(READ_TIMEOUT_MS) ?: emptyList() }
    private val workouts: List<Workout> by lazy { workoutRepo?.observeAll()?.snapshotBlocking(READ_TIMEOUT_MS) ?: emptyList() }

    /** What the «Базал» tab shows. */
    data class BasalView(
        /** Basal judged from ordinary days' quiet stretches (owner request 2026-12-01). */
        val drift: BasalDrift.Result,
        /** Its dose suggestion, sized by the saved ISF, else the records' estimate (drift taken out). */
        val suggestion: BasalDrift.Suggestion,
        /** Dawn rise on fasted nights — a long basal can't target it without night lows. */
        val dawn: DawnPhenomenon.Result,
    )

    /**
     * Computed off the main thread: learning the model (forecast timing included) takes
     * a noticeable moment on a phone — the tab must not freeze while it runs. Null until ready.
     */
    val basalView: StateFlow<BasalView?> = flow {
        val now = clock.instant()
        val zone = ZoneId.systemDefault()
        val model = PersonalModel.learn(cgm, meals, doses, workouts, zone, now)
        emit(
            BasalView(
                drift = model.basal,
                suggestion = BasalDrift.suggest(model.basal, doses, coefficients?.isfMgDl() ?: model.isfMgDl, now),
                dawn = DawnPhenomenon.detect(cgm, meals, doses, zone, now),
            ),
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Lazily, null)

    private val english = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun setEnglish(value: Boolean) {
        english.value = value
    }

    /**
     * «Советы» (owner request 2026-12-02): the last two weeks read against the consensus
     * targets, the 24-h profile and the patterns — off the main thread, after the model.
     */
    val insights: StateFlow<org.universalcgm.core.model.GlucoseInsights.Report?> = kotlinx.coroutines.flow.combine(
        basalView.filterNotNull(),
        english,
        settings?.settings ?: kotlinx.coroutines.flow.flowOf(null),
    ) { basal, en, s ->
        org.universalcgm.core.model.GlucoseInsights.analyze(
            cgm, meals, doses,
            lowMgDl = s?.targetLowMgDl ?: 70.0,
            highMgDl = s?.targetHighMgDl ?: 180.0,
            zone = ZoneId.systemDefault(),
            now = clock.instant(),
            english = en,
            dawn = basal.dawn,
            basal = basal.suggestion,
        )
    }.flowOn(kotlinx.coroutines.Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Lazily, null)

    val entries: StateFlow<List<HealthEntry>> = healthRepo.observeAll()
        .map { it.sortedByDescending { e -> e.at } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun latestFor(metricId: String): HealthEntry? =
        entries.value.firstOrNull { it.metricId == metricId }

    fun isDue(metric: HealthMetric): Boolean {
        if (metric.checkIntervalMonths <= 0) return false
        val latest = latestFor(metric.id) ?: return true
        val monthsSince = Duration.between(latest.at, clock.instant()).toDays() / 30
        return monthsSince >= metric.checkIntervalMonths
    }

    /**
     * Adds one more entry — never replaces (owner request 2026-12-01: «значения можно
     * добавлять сколько угодно раз», the history is the dynamics). [at] = when the value
     * was measured (a lab result from last month), now by default.
     */
    fun save(metricId: String, score: Int, numericValue: Double? = null, unit: String? = null, at: Instant? = null) {
        viewModelScope.launch {
            healthRepo.save(HealthEntry(UUID.randomUUID(), metricId, at ?: clock.instant(), score, numericValue, unit))
        }
    }

    fun delete(id: UUID) {
        viewModelScope.launch { healthRepo.delete(id) }
    }

    fun entriesFor(metricId: String): List<HealthEntry> =
        entries.value.filter { it.metricId == metricId }.sortedByDescending { it.at }

    /** The app clock, for the pure next-check/dynamics wording in the UI. */
    fun now(): Instant = clock.instant()

    // ------------------------------------------------ height & weight (owner 2026-11-30)

    /**
     * Persists the BMI card's inputs (owner request 2026-11-30: «введенные данные
     * запоминать») — height as a hidden support metric, weight as the catalog's «Вес»
     * metric, so its card picks the value, the dynamics and the re-check hint up too.
     */
    fun saveHeightWeight(heightCm: Double, weightKg: Double) {
        viewModelScope.launch {
            val now = clock.instant()
            healthRepo.save(HealthEntry(UUID.randomUUID(), HEIGHT_METRIC_ID, now, 10, heightCm, "см"))
            healthRepo.save(HealthEntry(UUID.randomUUID(), WEIGHT_METRIC_ID, now, 10, weightKg, "кг"))
        }
    }

    private companion object {
        const val READ_TIMEOUT_MS = 1000L

        /** Hidden support metric: only the BMI card reads it, no card of its own. */
        const val HEIGHT_METRIC_ID = "height"
        const val WEIGHT_METRIC_ID = "weight"
    }

    /** Latest CGM glucose, mg/dL. */
    val latestGlucoseMgDl: Double? =
        cgm.filter { it.sourceType == MeasurementSource.CGM }.maxByOrNull { it.measuredAt }?.valueMgDl

    /** CGM trend from the last two points 3-15 min apart. */
    val latestTrend: Double? by lazy {
        GlucoseTrend.rateOf(cgm.filter { it.sourceType == MeasurementSource.CGM }.sortedBy { it.measuredAt })
    }

    // ------------------------------------------------ Ketones (owner request 2026-11-30)

    fun ketonesEnabled(): Boolean = ketoneRepo != null

    /** Ketone measurements, newest first. */
    val ketones: StateFlow<List<KetoneMeasurement>> = (ketoneRepo?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()))
        .map { it.sortedByDescending { k -> k.at } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Ketoacidosis banner for the latest measurement (null = fresh and normal, or stale). */
    fun ketoneAdvice(latest: KetoneMeasurement?, english: Boolean) = KetoneAdvice.advise(
        ketonesMmolL = latest?.valueMmolL,
        minutesSinceKetones = latest?.let { Duration.between(it.at, clock.instant()).toMinutes() },
        glucoseMgDl = latestGlucoseMgDl,
        english = english,
    )

    fun addKetone(valueMmolL: Double, at: java.time.Instant?) {
        val repo = ketoneRepo ?: return
        viewModelScope.launch {
            repo.save(KetoneMeasurement(UUID.randomUUID(), at ?: clock.instant(), valueMmolL))
        }
    }

    fun deleteKetone(id: UUID) {
        val repo = ketoneRepo ?: return
        viewModelScope.launch { repo.delete(id) }
    }

    // ------------------------------------------------ Basal test (delegated)

    val basalTestStart get() = basalSession.startAt

    fun basalTestPreconditions(english: Boolean = false): List<String> = basalSession.preconditions(english)

    fun startBasalTest(): Boolean = basalSession.start()

    fun stopBasalTest(): BasalRateTest.Result? = basalSession.stop()

    fun cancelBasalTest() = basalSession.cancel()
}

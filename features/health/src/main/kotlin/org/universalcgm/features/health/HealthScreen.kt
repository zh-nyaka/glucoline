package org.universalcgm.features.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import org.universalcgm.core.database.HealthEntryRepository
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.model.BolusCalculator
import org.universalcgm.core.model.CarbRatioEstimator
import org.universalcgm.core.model.InsulinSensitivityEstimator
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.HealthCatalog
import org.universalcgm.core.model.HealthEntry
import org.universalcgm.core.model.HealthMetric
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.TimeOfDaySegments
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import java.time.Duration
import java.time.Instant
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
    private val clock: java.time.Clock,
    private val doseRepo: org.universalcgm.core.database.InsulinDoseRepository? = null,
    private val mealRepo: org.universalcgm.core.database.CarbMealRepository? = null,
    private val measureRepo: org.universalcgm.core.database.MeasurementRepository? = null,
    /** The cycle-day source for the phase factors (owner request 2026-11-27). */
    private val cycleStore: org.universalcgm.core.database.CycleStore? = null,
) : ViewModel() {

    // Observed data for the estimators and calculator.
    val doses: List<org.universalcgm.core.model.InsulinDose> by lazy {
        doseRepo?.let { repo ->
            // Read once at ViewModel creation — sufficient for the calculator.
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(1000) { repo.observeAll().firstOrNull() }
            } ?: emptyList()
        } ?: emptyList()
    }
    val meals: List<org.universalcgm.core.model.CarbMeal> by lazy {
        mealRepo?.let { repo ->
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(1000) { repo.observeAll().firstOrNull() }
            } ?: emptyList()
        } ?: emptyList()
    }
    val cgm: List<Measurement> by lazy {
        measureRepo?.let { repo ->
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(1000) { repo.observeAll().firstOrNull() }
            } ?: emptyList()
        } ?: emptyList()
    }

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

    /**
     * Data-driven ISF (mg/dL/U), owner request 2026-11-27: the correction-test median
     * from the user's own curve when there is one, else the 1800/TDD rule.
     */
    val chartIsf: Double? by lazy {
        InsulinSensitivityEstimator.estimate(doses, meals, cgm, clock.instant()).medianIsfMgDl
            ?: autoIsf
    }

    /** 1800/TDD rule, mg/dL/U. */
    val autoIsf: Double? by lazy {
        val tdd = CarbRatioEstimator.tdd(doses, clock.instant())
        if (tdd > 0) 1800.0 / tdd else null
    }

    /** Data-driven carb ratio (g/U) from the meal analysis, using [chartIsf]. */
    val chartCarbRatio: Double? by lazy {
        val isf = chartIsf ?: return@lazy null
        CarbRatioEstimator.estimate(meals, doses, cgm, isf, clock.instant())?.medianCarbRatio
    }

    // ------------------------------------------------ Time of day / cycle / dawn (owner 2026-11-27)

    /** ISF per 6-hour segment (correction-test medians; null median = no usable events). */
    val isfBySegment: List<TimeOfDaySegments.SegmentMedian> by lazy {
        val zone = java.time.ZoneId.systemDefault()
        val events = InsulinSensitivityEstimator.estimate(doses, meals, cgm, clock.instant()).events
        TimeOfDaySegments.medianBySegment(events, { it.dose.injectedAt }, { it.isfMgDl }, zone)
    }

    /** Carb ratio per 6-hour segment (meal-analysis medians). */
    val carbRatioBySegment: List<TimeOfDaySegments.SegmentMedian> by lazy {
        val zone = java.time.ZoneId.systemDefault()
        val isf = chartIsf ?: return@lazy emptyList()
        val events = CarbRatioEstimator.estimate(meals, doses, cgm, isf, clock.instant())?.events
            ?: return@lazy emptyList()
        TimeOfDaySegments.medianBySegment(events, { it.meal.eatenAt }, { it.carbRatio }, zone)
    }

    /** Dawn-phenomenon detection over the last 30 nights (fasted 03→08 rises). */
    val dawn: org.universalcgm.core.model.DawnPhenomenon.Result by lazy {
        org.universalcgm.core.model.DawnPhenomenon.detect(
            cgm, meals, doses, java.time.ZoneId.systemDefault(), clock.instant(),
        )
    }

    /** Current day-of-cycle (null = no start set); set via [setCycleStart]. */
    private val _cycleDay = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
    val cycleDay: kotlinx.coroutines.flow.StateFlow<Int?> = _cycleDay.asStateFlow()

    /** Cycle accounting on/off (owner request 2026-11-27 evening): off = time-of-day only. */
    private val _cycleEnabled = kotlinx.coroutines.flow.MutableStateFlow(true)
    val cycleEnabled: kotlinx.coroutines.flow.StateFlow<Boolean> = _cycleEnabled.asStateFlow()

    init {
        _cycleEnabled.value = cycleStore?.cycleEnabled() ?: true
        _cycleDay.value = cycleStore?.dayOfCycle(java.time.LocalDate.now(clock))
    }

    fun setCycleStart(date: java.time.LocalDate) {
        cycleStore?.setLastStart(date)
        _cycleDay.value = cycleStore?.dayOfCycle(java.time.LocalDate.now(clock))
    }

    fun setCycleEnabled(enabled: Boolean) {
        cycleStore?.setCycleEnabled(enabled)
        _cycleEnabled.value = enabled
    }

    /** ФЧИ множитель текущего дня цикла (1.0 when off or unset). */
    fun cycleIsfFactor(): Double =
        if (_cycleEnabled.value) {
            _cycleDay.value?.let { org.universalcgm.core.model.MenstrualCycle.isfFactor(it) } ?: 1.0
        } else 1.0

    /** УК множитель текущего дня цикла. */
    fun cycleCarbRatioFactor(): Double =
        if (_cycleEnabled.value) {
            _cycleDay.value?.let { org.universalcgm.core.model.MenstrualCycle.carbRatioFactor(it) } ?: 1.0
        } else 1.0

    /** The current cycle phase, or null when off/unset. */
    fun cyclePhase(): org.universalcgm.core.model.MenstrualCycle.Phase? =
        if (_cycleEnabled.value) {
            _cycleDay.value?.let { org.universalcgm.core.model.MenstrualCycle.phase(it) }
        } else null

    /** Latest CGM glucose, mg/dL. */
    val latestGlucoseMgDl: Double? =
        cgm.filter { it.sourceType == MeasurementSource.CGM }.maxByOrNull { it.measuredAt }?.valueMgDl

    /** CGM trend from the last two points 3-15 min apart. */
    val latestTrend: Double? by lazy {
        val sorted = cgm.filter { it.sourceType == MeasurementSource.CGM }.sortedBy { it.measuredAt }
        if (sorted.size < 2) return@lazy null
        val latest = sorted.last()
        val baseline = sorted.dropLast(1).lastOrNull {
            val minutes = Duration.between(it.measuredAt, latest.measuredAt).toMillis() / 60_000.0
            minutes in 3.0..15.0
        } ?: return@lazy null
        val minutes = Duration.between(baseline.measuredAt, latest.measuredAt).toMillis() / 60_000.0
        if (minutes >= 3.0) (latest.valueMgDl - baseline.valueMgDl) / minutes else null
    }

    // ------------------------------------------------ Basal test

    var basalTestStart: Instant? = null
        private set

    fun basalTestPreconditions(): List<String> {
        val glucose = latestGlucoseMgDl ?: return listOf("нет данных CGM")
        val bolusAgo = doses
            .filter { org.universalcgm.core.model.InsulinCatalog.byId(it.profileId)?.kind?.bolus == true }
            .maxByOrNull { it.injectedAt }
            ?.let { Duration.between(it.injectedAt, clock.instant()).toMinutes() }
        val mealAgo = meals.maxByOrNull { it.eatenAt }
            ?.let { Duration.between(it.eatenAt, clock.instant()).toMinutes() }
        return org.universalcgm.core.model.BasalRateTest.checkPreconditions(
            glucoseMgDl = glucose,
            trendMgDlPerMin = latestTrend,
            lastBolusMinutesAgo = bolusAgo,
            lastMealMinutesAgo = mealAgo,
        )
    }

    fun startBasalTest(): Boolean {
        if (basalTestPreconditions().isNotEmpty()) return false
        basalTestStart = clock.instant()
        return true
    }

    fun stopBasalTest(): org.universalcgm.core.model.BasalRateTest.Result? {
        val start = basalTestStart ?: return null
        basalTestStart = null
        return org.universalcgm.core.model.BasalRateTest.analyze(cgm, start, clock.instant())
    }

    fun cancelBasalTest() {
        basalTestStart = null
    }
}

@Composable
fun HealthScreen(viewModel: HealthViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val english = currentLanguage(context) == "en"
    var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }

    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
        TabRow(selectedTabIndex = tab) {
            listOf(
                R.string.h_tab_metrics,
                R.string.h_tab_calc,
                R.string.h_tab_basal,
            ).forEachIndexed { i, res ->
                Tab(
                    selected = tab == i,
                    onClick = { tab = i },
                    text = { Text(stringResource(res), maxLines = 1) },
                )
            }
        }
        when (tab) {
            0 -> MetricsTab(viewModel, english)
            1 -> CalculatorTab(viewModel)
            else -> BasalTestTab(viewModel)
        }
    }
}

// ================================================================ Metrics tab

@Composable
private fun MetricsTab(viewModel: HealthViewModel, english: Boolean) {
    var editing by remember { mutableStateOf<HealthMetric?>(null) }
    var heightCm by remember { mutableStateOf("") }
    var weightKg by remember { mutableStateOf("") }

    LazyColumn(
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Height & weight → BMI (owner request 2026-11-27: lives with the metrics now).
        item(key = "h_bmi") { BmiCard(heightCm, weightKg, english, onHeight = { heightCm = it }, onWeight = { weightKg = it }) }
        val grouped = HealthCatalog.all.groupBy { it.category }
        grouped.entries.sortedBy { (cat, _) ->
            if (cat == org.universalcgm.core.model.HealthCategory.LAB) 0 else 1
        }.forEach { (category, metrics) ->
            item(key = "h_${category.name}") {
                Text(
                    if (english) category.labelEn else category.labelRu,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp).semantics { heading() },
                )
            }
            items(metrics, key = { it.id }) { metric ->
                HealthMetricCard(
                    metric = metric,
                    latest = viewModel.latestFor(metric.id),
                    isDue = viewModel.isDue(metric),
                    history = viewModel.entriesFor(metric.id),
                    onRate = { editing = metric },
                    onDelete = { viewModel.delete(it) },
                    english = english,
                )
            }
        }
    }

    editing?.let { metric ->
        RatingDialog(
            metric = metric,
            onSave = { score, value, unit -> viewModel.save(metric.id, score, value, unit); editing = null },
            onDismiss = { editing = null },
            english = english,
        )
    }
}

@Composable
private fun HealthMetricCard(
    metric: HealthMetric,
    latest: HealthEntry?,
    isDue: Boolean,
    history: List<HealthEntry>,
    onRate: () -> Unit,
    onDelete: (UUID) -> Unit,
    english: Boolean,
) {
    val name = if (english) metric.nameEn else metric.name
    val dueColor = if (isDue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleSmall)
                    latest?.let {
                        Text(TimeFormat.date(it.at), style = MaterialTheme.typography.bodySmall,
                            color = if (isDue) dueColor else MaterialTheme.colorScheme.onSurfaceVariant)
                    } ?: Text("—", style = MaterialTheme.typography.bodySmall, color = dueColor)
                }
                latest?.let {
                    Column(horizontalAlignment = Alignment.End) {
                        it.numericValue?.let { v ->
                            Text(
                                if (v == v.toInt().toDouble()) "${v.toInt()}" else "%.1f".format(v),
                                style = MaterialTheme.typography.headlineLarge,
                                color = if (isDue) dueColor else MaterialTheme.colorScheme.primary,
                            )
                            it.unit?.let { u -> Text(u, style = MaterialTheme.typography.labelSmall) }
                        } ?: StarRow(it.score)
                    }
                }
            }
            if (isDue) {
                Text(
                    if (english) "check due (${metric.checkIntervalMonths} mo)" else "пора проверить (${metric.checkIntervalMonths} мес)",
                    style = MaterialTheme.typography.labelSmall, color = dueColor,
                )
            }
            OutlinedButton(onClick = onRate, modifier = Modifier.fillMaxWidth()) {
                Text(if (english) "Rate" else "Оценить")
            }
            if (history.size > 1) {
                history.take(5).forEach { entry ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(TimeFormat.date(entry.at), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                        Text("${entry.score}/10", style = MaterialTheme.typography.labelSmall)
                        IconButton(onClick = { onDelete(entry.id) }) {
                            Icon(Icons.Filled.Close, contentDescription = "delete", modifier = Modifier.padding(0.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RatingDialog(
    metric: HealthMetric,
    onSave: (Int, Double?, String?) -> Unit,
    onDismiss: () -> Unit,
    english: Boolean,
) {
    var score by remember { mutableFloatStateOf(5f) }
    var valueText by remember { mutableStateOf("") }
    var starsTouched by remember { mutableStateOf(false) }
    val name = if (english) metric.nameEn else metric.name

    val numericValue = valueText.trim().replace(',', '.').toDoubleOrNull()
    if (metric.isLabValue && numericValue != null && !starsTouched) {
        val autoScore = autoStars(metric.id, numericValue)
        if (autoScore != null && autoScore != score.toInt()) score = autoScore.toFloat()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "close") }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (metric.isLabValue) {
                    OutlinedTextField(
                        value = valueText,
                        onValueChange = { valueText = it; starsTouched = false },
                        label = { Text(if (english) "Value" else "Значение") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(10) { i ->
                        Text(
                            if (i < score.toInt()) "★" else "☆",
                            style = MaterialTheme.typography.headlineMedium,
                            color = if (i < score.toInt()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.weight(1f).let { m ->
                                m.then(Modifier.padding(0.dp))
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(score.toInt(), numericValue, null)
            }) { Text(if (english) "Save" else "Сохранить") }
        },
    )
}

@Composable
private fun StarRow(score: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(10) { i ->
            Text(
                if (i < score) "★" else "☆",
                style = MaterialTheme.typography.titleMedium,
                color = if (i < score) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }
}

private fun autoStars(metricId: String, value: Double): Int? = when (metricId) {
    "hba1c" -> when {
        value < 5.0 -> 10; value < 5.5 -> 9; value < 6.0 -> 8; value < 6.5 -> 7
        value < 7.0 -> 6; value < 7.5 -> 5; value < 8.0 -> 4; value < 8.5 -> 3
        value < 9.0 -> 2; else -> 1
    }
    "lipids" -> when {
        value < 4.0 -> 10; value < 5.0 -> 8; value < 6.0 -> 6; value < 7.0 -> 4; else -> 2
    }
    "creatinine" -> when {
        value > 90 -> 10; value > 60 -> 7; value > 30 -> 4; else -> 1
    }
    "urine_acr" -> when {
        value < 3.0 -> 10; value < 30.0 -> 6; else -> 2
    }
    "blood_pressure" -> when {
        value < 120 -> 10; value < 130 -> 8; value < 140 -> 6; else -> 3
    }
    else -> null
}

// ================================================================ BMI (in Показатели)

/** Height & weight inputs with the live BMI value + star row (owner 2026-11-27). */
@Composable
private fun BmiCard(
    heightCm: String,
    weightKg: String,
    english: Boolean,
    onHeight: (String) -> Unit,
    onWeight: (String) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (english) "Height & weight (BMI)" else "Рост и вес (ИМТ)",
                style = MaterialTheme.typography.titleSmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = heightCm,
                    onValueChange = onHeight,
                    label = { Text(if (english) "Height, cm" else "Рост, см") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = weightKg,
                    onValueChange = onWeight,
                    label = { Text(if (english) "Weight, kg" else "Вес, кг") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
            val h = heightCm.replace(',', '.').toDoubleOrNull()
            val w = weightKg.replace(',', '.').toDoubleOrNull()
            if (h != null && h > 0 && w != null && w > 0) {
                val bmi = w / ((h / 100) * (h / 100))
                val bmiStars = when {
                    bmi in 18.5..25.0 -> 10
                    bmi in 25.0..30.0 -> 7
                    bmi in 30.0..35.0 -> 4
                    bmi < 18.5 -> 3
                    else -> 2
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("BMI: ${"%.1f".format(bmi)}", style = MaterialTheme.typography.headlineLarge)
                    }
                    StarRow(bmiStars)
                }
            }
        }
    }
}

// ================================================================ Calculator tab

@Composable
private fun CalculatorTab(viewModel: HealthViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val english = currentLanguage(context) == "en"
    // Owner request 2026-11-27: coefficients differ by time of day — the segment
    // starts on the CURRENT one and «Рассчитать по данным» fills ITS medians.
    val segments = org.universalcgm.core.model.TimeOfDaySegments.SEGMENTS
    var segmentIndex by remember {
        val hour = java.time.LocalTime.now().hour
        mutableStateOf(segments.indexOfFirst { hour >= it.startHour && hour < it.endHour }.coerceAtLeast(0))
    }
    val cycleDay by viewModel.cycleDay.collectAsStateWithLifecycle()
    val cycleEnabled by viewModel.cycleEnabled.collectAsStateWithLifecycle()
    var showCyclePicker by remember { mutableStateOf(false) }
    var carbsText by remember { mutableStateOf("") }
    var dropText by remember { mutableStateOf("") }
    var proteinText by remember { mutableStateOf("") }
    var fatText by remember { mutableStateOf("") }
    var ratioText by remember { mutableStateOf(viewModel.chartCarbRatio?.let { "%.1f".format(it) } ?: "") }
    var isfText by remember { mutableStateOf(viewModel.chartIsf?.let { GlucoseFormat.value(it, GlucoseUnit.MMOL_L) } ?: "") }

    // The fields are the coefficients (owner request 2026-11-27): manual entry wins;
    // «Рассчитать по данным» refills them from the curve estimates.
    val carbRatio = ratioText.replace(',', '.').toDoubleOrNull() ?: viewModel.chartCarbRatio ?: 0.0
    // The ФЧИ field is mmol/L/U — convert to the mg/dL/U the calculator consumes.
    // (Bug fix: the field used to be ignored in favour of the estimate.)
    val isfMgDl = isfText.replace(',', '.').toDoubleOrNull()?.let { it * 18.0182 }
        ?: viewModel.chartIsf ?: 0.0

    val foodResult = remember(carbsText, carbRatio, isfMgDl) {
        val carbs = carbsText.trim().replace(',', '.').toDoubleOrNull()
        if (carbs != null && carbs > 0 && carbRatio > 0) {
            BolusCalculator.calculate(
                carbsGrams = carbs,
                glucoseMgDl = viewModel.latestGlucoseMgDl,
                carbRatioGPerUnit = carbRatio,
                isfMgDlPerUnit = isfMgDl,
                trendMgDlPerMin = viewModel.latestTrend,
            )
        } else null
    }

    val corrResult = remember(dropText, isfMgDl) {
        val drop = dropText.trim().replace(',', '.').toDoubleOrNull()
        if (drop != null && drop > 0 && isfMgDl > 0) {
            BolusCalculator.correctionUnits(drop, isfMgDl)
        } else null
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(if (english) "Dose calculator" else "Калькулятор дозы", style = MaterialTheme.typography.titleMedium)

        // The 6-hour segment chips (owner request 2026-11-27): current time preselected,
        // the usable-event count per segment visible.
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            segments.forEachIndexed { i, seg ->
                val isfCount = viewModel.isfBySegment.getOrNull(i)?.count ?: 0
                val crCount = viewModel.carbRatioBySegment.getOrNull(i)?.count ?: 0
                androidx.compose.material3.FilterChip(
                    selected = segmentIndex == i,
                    onClick = { segmentIndex = i },
                    label = { Text("${seg.label} · ${maxOf(isfCount, crCount)}") },
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = ratioText,
                onValueChange = { ratioText = it },
                label = { Text(if (english) "Carb ratio (g/U)" else "УК (г/ЕД)") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = isfText,
                onValueChange = { isfText = it },
                label = { Text(if (english) "ISF (mmol/L/U)" else "ФЧИ (ммоль/л/ЕД)") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }
        // Owner request 2026-11-27: what УК and ФЧИ mean — a small note under the fields.
        Text(
            if (english) {
                "CR = grams of carbs covered by 1 U. ISF = how far 1 U drops glucose."
            } else {
                "УК = сколько грамм углеводов покрывает 1 ЕД. ФЧИ = на сколько ммоль/л опускает 1 ЕД."
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = {
                // Owner request 2026-11-27: the SELECTED segment's medians (fallback:
                // overall), then the current cycle-day factors on top.
                val segIsf = viewModel.isfBySegment.getOrNull(segmentIndex)?.median ?: viewModel.chartIsf
                val segCr = viewModel.carbRatioBySegment.getOrNull(segmentIndex)?.median ?: viewModel.chartCarbRatio
                segCr?.let { ratioText = "%.1f".format(it * viewModel.cycleCarbRatioFactor()) }
                segIsf?.let { isfText = GlucoseFormat.value(it * viewModel.cycleIsfFactor(), GlucoseUnit.MMOL_L) }
            },
            enabled = viewModel.chartCarbRatio != null || viewModel.chartIsf != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (english) "Estimate from my data" else "Рассчитать по данным")
        }
        if (viewModel.chartCarbRatio == null && viewModel.chartIsf == null) {
            Text(
                if (english) "no data yet — enter by hand" else "данных пока нет — введите вручную",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val segIsf = viewModel.isfBySegment.getOrNull(segmentIndex)?.median
            val segCr = viewModel.carbRatioBySegment.getOrNull(segmentIndex)?.median
            if (segIsf != null || segCr != null) {
                Text(
                    if (english) {
                        "${segments[segmentIndex].label}: segment medians" +
                            (if (viewModel.isfBySegment[segmentIndex].count < 3) " (few events)" else "")
                    } else {
                        "${segments[segmentIndex].label}: медианы сегмента" +
                            (if (viewModel.isfBySegment[segmentIndex].count < 3) " (мало событий)" else "")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    if (english) "${segments[segmentIndex].label}: no events — overall estimates"
                    else "${segments[segmentIndex].label}: событий нет — общие оценки",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Dawn phenomenon (owner request 2026-11-27): the data-driven 03→08 rise,
        // plus the morning-sensitivity note while in the dawn window.
        val dawn = viewModel.dawn
        val hour = java.time.LocalTime.now().hour
        if (dawn.medianRiseMgDl != null || org.universalcgm.core.model.DawnPhenomenon.inDawnWindow(hour)) {
            Text(
                buildString {
                    if (english) {
                        dawn.medianRiseMgDl?.let {
                            val mmol = it / 18.0182
                            append("Dawn phenomenon: 3→8 h rise +${"%.1f".format(mmol)} mmol/L")
                            if (dawn.present) append(" — mornings are less sensitive")
                            else append(" — mild")
                            append(" (${dawn.nights.size} nights).")
                        } ?: append("Dawn window (4–9 h): morning sensitivity is often lower.")
                    } else {
                        dawn.medianRiseMgDl?.let {
                            val mmol = it / 18.0182
                            append("Феномен рассвета: подъём 3→8 ч +${"%.1f".format(mmol)} ммоль/л")
                            if (dawn.present) append(" — утром чувствительность ниже")
                            else append(" — слабый")
                            append(" (${dawn.nights.size} ночей).")
                        } ?: append("Окно феномена рассвета (4–9 ч): утром чувствительность часто ниже.")
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (dawn.present) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Cycle day + phase (owner request 2026-11-27): the factors applied to the
        // estimates come from here and are always shown, never silent.
        // Owner request (evening): a checkbox ENABLES cycle accounting — without it
        // only the time-of-day segments apply.
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = cycleEnabled,
                            role = androidx.compose.ui.semantics.Role.Checkbox,
                            onValueChange = { viewModel.setCycleEnabled(it) },
                        ),
                ) {
                    Checkbox(checked = cycleEnabled, onCheckedChange = null)
                    Text(
                        if (english) "Account for the cycle" else "Учитывать цикл",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (cycleEnabled) {
                    if (cycleDay == null) {
                        OutlinedButton(onClick = { showCyclePicker = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (english) "Set cycle start" else "Задать начало цикла")
                        }
                    } else {
                        val phase = viewModel.cyclePhase()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (english) "Cycle: day $cycleDay · ${phase?.labelEn ?: "?"}"
                                else "Цикл: день $cycleDay · ${phase?.label ?: "?"}",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { showCyclePicker = true }) {
                                Text(if (english) "change" else "изменить")
                            }
                        }
                        val isfF = viewModel.cycleIsfFactor()
                        val crF = viewModel.cycleCarbRatioFactor()
                        if (isfF < 1.0 || crF < 1.0) {
                            Text(
                                if (english) {
                                    "This phase reads more resistant — the estimates above are ×${"%.2f".format(crF)} (CR) and ×${"%.2f".format(isfF)} (ISF)."
                                } else {
                                    "В этой фазе чувствительность обычно ниже — оценки выше умножены: УК ×${"%.2f".format(crF)}, ФЧИ ×${"%.2f".format(isfF)}."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                if (english) "Follicular phase — no cycle adjustment."
                                else "Фолликулярная фаза — без коррекции цикла.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        Text(if (english) "For food" else "На еду", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = carbsText,
            onValueChange = { carbsText = it },
            label = { Text(if (english) "Carbs, g" else "Углеводы, г") },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        foodResult?.let { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val doseStr = if (r.units == r.units.toInt().toDouble()) "${r.units.toInt()}" else "${r.units}"
                    Text("$doseStr ${if (english) "U" else "ЕД"}", style = MaterialTheme.typography.headlineLarge)
                    Text(r.adviceText, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        HorizontalDivider()

        Text(if (english) "Correction" else "Коррекция", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = dropText,
            onValueChange = { dropText = it },
            label = { Text(if (english) "Drop by, mmol/L" else "Снизить на, ммоль/л") },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        corrResult?.let { units ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    val doseStr = if (units == units.toInt().toDouble()) "${units.toInt()}" else "$units"
                    Text("$doseStr ${if (english) "U" else "ЕД"}", style = MaterialTheme.typography.headlineLarge)
                }
            }
        }

        HorizontalDivider()

        // Owner request 2026-11-27: the FPU formula — insulin for protein & fat.
        Text(
            if (english) "Protein & fat (FPU)" else "Белки и жиры (FPU)",
            style = MaterialTheme.typography.titleSmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = proteinText,
                onValueChange = { proteinText = it },
                label = { Text(if (english) "Protein, g" else "Белки, г") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = fatText,
                onValueChange = { fatText = it },
                label = { Text(if (english) "Fat, g" else "Жиры, г") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }
        val proteinNow = proteinText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
        val fatNow = fatText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
        org.universalcgm.core.model.FatProteinInsulin.compute(proteinNow, fatNow, carbRatio)?.let { d ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val us = if (d.units == d.units.toInt().toDouble()) "${d.units.toInt()}" else "%.1f".format(d.units)
                    Text(
                        "+$us ${if (english) "U" else "ЕД"} ${if (english) "after ${d.afterHours} h" else "через ${d.afterHours} ч"}",
                        style = MaterialTheme.typography.headlineLarge,
                    )
                    Text(
                        "≈${"%.0f".format(d.hiddenCarbsGrams)} ${if (english) "g late carbs" else "г поздних углеводов"} · " +
                            "${if (english) "extended over ${d.durationHours} h (FPU ${"%.1f".format(d.fpu)})" else "продлённо за ${d.durationHours} ч (FPU ${"%.1f".format(d.fpu)})"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    // The cycle-start picker (owner request 2026-11-27).
    if (showCyclePicker) {
        CycleDatePickerHost { date ->
            viewModel.setCycleStart(date)
            showCyclePicker = false
        }
    }
}

/** A compact M3 date picker limited to today and the past (cycle start). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun CycleDatePickerHost(onPick: (java.time.LocalDate) -> Unit) {
    val todayUtcMs = remember {
        java.time.LocalDate.now().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
    }
    val picker = androidx.compose.material3.rememberDatePickerState(
        initialSelectedDateMillis = todayUtcMs,
        selectableDates = object : androidx.compose.material3.SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayUtcMs
        },
    )
    androidx.compose.material3.DatePickerDialog(
        onDismissRequest = { onPick(java.time.LocalDate.now()) },
        confirmButton = {
            TextButton(onClick = {
                picker.selectedDateMillis?.let { ms ->
                    onPick(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).toLocalDate())
                } ?: onPick(java.time.LocalDate.now())
            }) { Text("OK") }
        },
    ) { androidx.compose.material3.DatePicker(picker) }
}

// ================================================================ Basal test tab

@Composable
private fun BasalTestTab(viewModel: HealthViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val english = currentLanguage(context) == "en"
    val running = viewModel.basalTestStart != null
    var result by remember { mutableStateOf<org.universalcgm.core.model.BasalRateTest.Result?>(null) }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(if (english) "Basal rate test" else "Тест базальной дозы", style = MaterialTheme.typography.titleMedium)

        if (!running && result == null) {
            Text(
                if (english) "Fast during the test — any glucose drift is your basal. No food, no bolus." else "Не ешьте и не колите болюс во время теста — любой сдвиг глюкозы покажет базальную дозу.",
                style = MaterialTheme.typography.bodyMedium,
            )
            val problems = viewModel.basalTestPreconditions()
            if (problems.isNotEmpty()) {
                Text(if (english) "Not ready:" else "Условия:", style = MaterialTheme.typography.titleSmall)
                problems.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                Button(onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth()) {
                    Text(if (english) "Start" else "Начать")
                }
            } else {
                Text("✓ ${if (english) "Ready to start" else "Можно начинать"}", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary)
                Button(
                    onClick = { viewModel.startBasalTest() },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (english) "Start" else "Начать") }
            }
        }

        if (running) {
            Text(if (english) "Test running…" else "Тест идёт…", style = MaterialTheme.typography.headlineMedium)
            Text(if (english) "No food, no bolus." else "Не ешьте, не колите болюс.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { result = viewModel.stopBasalTest() },
                    modifier = Modifier.weight(1f),
                ) { Text(if (english) "Stop" else "Остановить") }
                OutlinedButton(
                    onClick = { viewModel.cancelBasalTest() },
                    modifier = Modifier.weight(1f),
                ) { Text(if (english) "Cancel" else "Отменить") }
            }
        }

        result?.let { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        org.universalcgm.core.model.BasalRateTest.recommendation(r),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    r.startMgDl?.let {
                        Text("Начало: ${GlucoseFormat.value(it, GlucoseUnit.MMOL_L)}", style = MaterialTheme.typography.bodySmall)
                    }
                    r.endMgDl?.let {
                        Text("Конец: ${GlucoseFormat.value(it, GlucoseUnit.MMOL_L)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

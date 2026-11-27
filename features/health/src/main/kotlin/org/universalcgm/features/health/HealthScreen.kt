package org.universalcgm.features.health

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.universalcgm.core.model.HealthCatalog
import org.universalcgm.core.model.HealthEntry
import org.universalcgm.core.model.HealthMetric
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.database.HealthEntryRepository
import org.universalcgm.core.database.currentLanguage
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The «Здоровье» tab (owner request 2026-11-27): complication tracking by self-rating
 * 1–10 with recommended check intervals. HbA1c sits at the top (3-month lab value);
 * everything else is grouped by category. Each metric shows its latest score, the date,
 * and whether a check is due.
 */
class HealthViewModel(
    private val repository: HealthEntryRepository,
    private val clock: java.time.Clock,
) : ViewModel() {
    val entries: StateFlow<List<HealthEntry>> = repository.observeAll()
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
            repository.save(
                HealthEntry(
                    id = UUID.randomUUID(),
                    metricId = metricId,
                    at = clock.instant(),
                    score = score,
                    numericValue = numericValue,
                    unit = unit,
                ),
            )
        }
    }

    fun delete(id: UUID) {
        viewModelScope.launch { repository.delete(id) }
    }

    fun entriesFor(metricId: String): List<HealthEntry> =
        entries.value.filter { it.metricId == metricId }.sortedByDescending { it.at }
}

@Composable
fun HealthScreen(viewModel: HealthViewModel) {
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val english = currentLanguage(context) == "en"
    var editing by remember { mutableStateOf<HealthMetric?>(null) }
    // The basal test lives here now (owner: «не на главной» → moved to Health).
    var showBasalTest by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // The basal test button — first thing on the Health tab.
        item(key = "basal_test") {
            OutlinedButton(
                onClick = { showBasalTest = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (english) "＋ Basal rate test" else "＋ Базал-тест",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
        }
        // Group by category, HbA1c/Lab first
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
                    onDelete = { id -> viewModel.delete(id) },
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

    // The basal rate test dialog — a self-contained composable that needs access to
    // the Dashboard's CGM data. For now, it shows a placeholder; the full integration
    // lives in DashboardScreen (the dialog was moved there for data access).
    if (showBasalTest) {
        AlertDialog(
            onDismissRequest = { showBasalTest = false },
            title = { Text(if (english) "Basal rate test" else "Базал-тест") },
            text = {
                Text(
                    if (english)
                        "The basal rate test needs CGM data from the Home screen.\n\n" +
                        "1. Open Home, make sure the CGM stream is running\n" +
                        "2. Come back here and start the test\n" +
                        "3. Fast for the test window — don't eat or bolus\n" +
                        "4. Stop the test to see the analysis"
                    else
                        "Тесту нужны данные CGM с главного экрана.\n\n" +
                        "1. Откройте Главную — убедитесь, что приём CGM идёт\n" +
                        "2. Вернитесь сюда и запустите тест\n" +
                        "3. Не ешьте и не колите болюс во время теста\n" +
                        "4. Остановите тест, чтобы увидеть анализ"
                )
            },
            confirmButton = {
                TextButton(onClick = { showBasalTest = false }) { Text("OK") }
            },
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
                        Text(
                            TimeFormat.date(it.at),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isDue) dueColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } ?: Text(
                        "—",
                        style = MaterialTheme.typography.bodySmall,
                        color = dueColor,
                    )
                }
                // The numeric value (e.g. 6.3 for HbA1c) — prominent
                latest?.let {
                    Column(horizontalAlignment = Alignment.End) {
                        it.numericValue?.let { v ->
                            Text(
                                if (v == v.toInt().toDouble()) "${v.toInt()}" else "%.1f".format(v),
                                style = MaterialTheme.typography.headlineLarge,
                                color = if (isDue) dueColor else MaterialTheme.colorScheme.primary,
                            )
                            it.unit?.let { u -> Text(u, style = MaterialTheme.typography.labelSmall) }
                        } ?: run {
                            // No numeric value — show stars
                            StarRow(it.score)
                        }
                    }
                }
            }

            // Due indicator
            if (isDue) {
                Text(
                    if (english) "check due (${metric.checkIntervalMonths} mo)" else "пора проверить (${metric.checkIntervalMonths} мес)",
                    style = MaterialTheme.typography.labelSmall,
                    color = dueColor,
                )
            }

            // Rate button
            OutlinedButton(onClick = onRate, modifier = Modifier.fillMaxWidth()) {
                Text(if (english) "Rate" else "Оценить")
            }

            // History (last 5)
            if (history.size > 1) {
                history.take(5).forEach { entry ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(
                            TimeFormat.date(entry.at),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.weight(1f),
                        )
                        Text("${entry.score}/10", style = MaterialTheme.typography.labelSmall)
                        IconButton(onClick = { onDelete(entry.id) }, modifier = Modifier.padding(0.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "delete", modifier = Modifier.padding(0.dp).width(16.dp))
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
    var starsTouched by remember { mutableStateOf(false) } // user overrode the auto-stars?
    val name = if (english) metric.nameEn else metric.name
    val isLab = metric.isLabValue

    // Auto-derive stars from the numeric value (owner request 2026-11-27): entering
    // 6.3 for HbA1c automatically sets ~8 stars; 9.5 → ~2 stars, etc.
    val numericValue = valueText.trim().replace(',', '.').toDoubleOrNull()
    if (isLab && numericValue != null && !starsTouched) {
        val autoScore = autoStars(metric.id, numericValue)
        if (autoScore != null && autoScore != score.toInt()) {
            score = autoScore.toFloat()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "close")
                }
            }
        },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isLab) {
                    OutlinedTextField(
                        value = valueText,
                        onValueChange = {
                            valueText = it
                            starsTouched = false // typing resets the auto-stars
                        },
                        label = {
                            Text(if (english) "Value" else "Значение" + (if (metric.id == "hba1c") " (напр. 6.3)" else ""))
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (numericValue != null) {
                        Text(
                            if (english) "Stars auto-set — tap to override" else "Звёздочки проставлены — можно поменять",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    if (english) "Rate 1–10 (10 = best)" else "Оцените 1–10 (10 = отлично)",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    repeat(10) { i ->
                        Text(
                            if (i < score.toInt()) "★" else "☆",
                            style = MaterialTheme.typography.headlineMedium,
                            color = if (i < score.toInt()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    score = (i + 1).toFloat()
                                    starsTouched = true // manual override
                                },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val v = numericValue
                val unit = when {
                    metric.id == "hba1c" -> null
                    metric.id == "blood_pressure" -> "мм рт.ст."
                    metric.id == "weight" -> "кг"
                    else -> null
                }
                onSave(score.toInt(), v, unit)
            }) {
                Text(if (english) "Save" else "Сохранить")
            }
        },
    )
}

/**
 * Auto-derives a 1–10 star rating from the numeric value (owner request 2026-11-27).
 * Better values → more stars. Each metric has its own good/bad range.
 */
private fun autoStars(metricId: String, value: Double): Int? {
    return when (metricId) {
        // HbA1c: <5.0 → 10 stars (excellent), 5.0-5.5 → 9, 5.5-6.0 → 8, …, >10 → 1
        "hba1c" -> {
            when {
                value < 5.0 -> 10
                value < 5.5 -> 9
                value < 6.0 -> 8
                value < 6.5 -> 7
                value < 7.0 -> 6
                value < 7.5 -> 5
                value < 8.0 -> 4
                value < 8.5 -> 3
                value < 9.0 -> 2
                value < 10.0 -> 1
                else -> 1
            }
        }
        // Lipids (total cholesterol, mmol/L): <4.0 → 10, 4.0-5.0 → 8, …, >7.0 → 1
        "lipids" -> {
            when {
                value < 4.0 -> 10
                value < 5.0 -> 8
                value < 6.0 -> 6
                value < 7.0 -> 4
                else -> 2
            }
        }
        // Creatinine / eGFR (higher is better): >90 → 10, 60-90 → 7, 30-60 → 4, <30 → 1
        "creatinine" -> {
            when {
                value > 90 -> 10
                value > 60 -> 7
                value > 30 -> 4
                else -> 1
            }
        }
        // Urine albumin ACR (mg/mmol, lower is better): <3 → 10, 3-30 → 6, >30 → 2
        "urine_acr" -> {
            when {
                value < 3.0 -> 10
                value < 30.0 -> 6
                else -> 2
            }
        }
        // Blood pressure (systolic): <120 → 10, 120-130 → 8, 130-140 → 6, >140 → 3
        "blood_pressure" -> {
            when {
                value < 120 -> 10
                value < 130 -> 8
                value < 140 -> 6
                else -> 3
            }
        }
        // Weight (BMI range, kg — user judges): no auto
        "weight" -> null
        else -> null // non-lab metrics: no auto-stars
    }
}

/** A row of 10 stars showing the score. */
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

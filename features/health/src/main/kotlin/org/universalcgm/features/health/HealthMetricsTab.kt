package org.universalcgm.features.health
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.HealthCatalog
import org.universalcgm.core.model.HealthEntry
import org.universalcgm.core.model.HealthMetric
import org.universalcgm.core.model.parseDecimal
import org.universalcgm.core.ui.TimeFormat
import java.util.UUID

/** The «Метрики» tab: metric cards, the rating dialog, the BMI card. */
// ================================================================ Metrics tab

@Composable
internal fun MetricsTab(viewModel: HealthViewModel, english: Boolean) {
    var editing by remember { mutableStateOf<HealthMetric?>(null) }
    // The collected flow is what makes the saved data VISIBLE again: entries is
    // WhileSubscribed, so without a collector here its .value stays the initial empty
    // list and every card shows "—" forever (owner report 2026-11-30: «не запоминает»).
    // The list is READ below, so every Room emission recomposes the tab.
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val now = remember { viewModel.now() }

    LazyColumn(
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Height & weight → BMI (owner request 2026-11-27: lives with the metrics now);
        // since 2026-11-30 the inputs persist and weight joins the «Вес» metric card.
        item(key = "h_bmi") { BmiCard(viewModel, entries, english) }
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
                val history = entries.filter { it.metricId == metric.id }.sortedByDescending { it.at }
                val latest = history.firstOrNull()
                HealthMetricCard(
                    metric = metric,
                    latest = latest,
                    isDue = viewModel.isDue(metric),
                    history = history,
                    nextHint = latest?.let {
                        org.universalcgm.core.model.HealthSchedule.nextCheckHint(
                            it.at, metric.checkIntervalMonths, now, english,
                        )
                    },
                    dynamics = org.universalcgm.core.model.HealthSchedule.dynamicsHint(
                        history.getOrNull(0), history.getOrNull(1), english,
                    ),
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
            onSave = { score, value, unit, at -> viewModel.save(metric.id, score, value, unit, at); editing = null },
            onDismiss = { editing = null },
            english = english,
        )
    }
}

@Composable
internal fun HealthMetricCard(
    metric: HealthMetric,
    latest: HealthEntry?,
    isDue: Boolean,
    history: List<HealthEntry>,
    /** «проверить через 2 недели» / «пора проверить (опоздание …)» (owner 2026-11-30). */
    nextHint: String?,
    /** «6,8 → 6,3 (−0,5)» between the two newest entries (owner 2026-11-30). */
    dynamics: String?,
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
                    Text(name, style = MaterialTheme.typography.titleMedium)
                    latest?.let {
                        Text(TimeFormat.date(it.at), style = MaterialTheme.typography.bodySmall,
                            color = if (isDue) dueColor else MaterialTheme.colorScheme.onSurfaceVariant)
                    } ?: Text("—", style = MaterialTheme.typography.bodySmall, color = dueColor)
                    dynamics?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                latest?.let {
                    Column(horizontalAlignment = Alignment.End) {
                        it.numericValue?.let { v ->
                            Text(
                                org.universalcgm.core.model.HealthSchedule.formatValue(v, english),
                                style = MaterialTheme.typography.headlineLarge,
                                color = if (isDue) dueColor else MaterialTheme.colorScheme.primary,
                            )
                            it.unit?.let { u -> Text(unitDisplay(u, english), style = MaterialTheme.typography.labelSmall) }
                        } ?: StarRow(it.score)
                    }
                }
            }
            // The re-check countdown (owner request 2026-11-30: «а ля проверить через 2
            // недели») — always visible once there is data and a schedule.
            nextHint?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = dueColor)
            }
            // Owner request 2026-12-01: values are ADDED, as many times as needed — each one
            // stays in the history below, which is the dynamics.
            OutlinedButton(onClick = onRate, modifier = Modifier.fillMaxWidth()) {
                Text(
                    when {
                        metric.isLabValue -> if (english) "Add a value" else "Добавить значение"
                        else -> if (english) "Add a rating" else "Добавить оценку"
                    },
                )
            }
            var showAll by rememberSaveable(metric.id) { mutableStateOf(false) }
            if (history.isNotEmpty()) {
                Text(
                    (if (english) "History: " else "История: ") + history.size,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                (if (showAll) history else history.take(HISTORY_SHOWN)).forEachIndexed { i, entry ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(TimeFormat.date(entry.at), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                        val value = entry.numericValue
                            ?.let { org.universalcgm.core.model.HealthSchedule.formatValue(it, english) + (entry.unit?.let { unitDisplay(it, english) } ?: "") }
                            ?: "${entry.score}/10"
                        val delta = history.getOrNull(i + 1)?.let { older ->
                            org.universalcgm.core.model.HealthSchedule.deltaHint(entry, older, english)
                        }
                        Text(listOfNotNull(value, delta).joinToString(" "), style = MaterialTheme.typography.labelSmall)
                        IconButton(onClick = { onDelete(entry.id) }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = (if (english) "Delete the entry of " else "Удалить запись от ") + TimeFormat.date(entry.at),
                                modifier = Modifier.padding(0.dp),
                            )
                        }
                    }
                }
                if (history.size > HISTORY_SHOWN) {
                    androidx.compose.material3.TextButton(onClick = { showAll = !showAll }) {
                        Text(
                            if (showAll) (if (english) "Show less" else "Свернуть")
                            else (if (english) "Show all (${history.size})" else "Показать все (${history.size})"),
                        )
                    }
                }
            }
        }
    }
}

/** History rows shown before «Показать все». */
private const val HISTORY_SHOWN = 5

@Composable
internal fun BmiCard(viewModel: HealthViewModel, entries: List<HealthEntry>, english: Boolean) {
    var heightCm by remember { mutableStateOf("") }
    var weightKg by remember { mutableStateOf("") }
    // Owner request 2026-11-30: the inputs persist — prefilled from the stored entries
    // (blank fields only on the very first run, never after re-entering the tab).
    val savedHeight = entries.firstOrNull { it.metricId == "height" }?.numericValue
    val savedWeight = entries.firstOrNull { it.metricId == "weight" }?.numericValue
    LaunchedEffect(savedHeight, savedWeight) {
        if (heightCm.isBlank() && savedHeight != null) heightCm = formatBmiInput(savedHeight)
        if (weightKg.isBlank() && savedWeight != null) weightKg = formatBmiInput(savedWeight)
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (english) "Height & weight (BMI)" else "Рост и вес (ИМТ)",
                style = MaterialTheme.typography.titleMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = heightCm,
                    onValueChange = { heightCm = it },
                    label = { Text(if (english) "Height, cm" else "Рост, см", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = weightKg,
                    onValueChange = { weightKg = it },
                    label = { Text(if (english) "Weight, kg" else "Вес, кг", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
            // Weight dynamics between the two newest saved values (owner 2026-11-30).
            val weights = entries.filter { it.metricId == "weight" }.sortedByDescending { it.at }
            org.universalcgm.core.model.HealthSchedule.dynamicsHint(weights.getOrNull(0), weights.getOrNull(1), english)
                ?.let {
                    Text(
                        (if (english) "Weight: " else "Вес: ") + it + " кг",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            val h = heightCm.parseDecimal()
            val w = weightKg.parseDecimal()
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
                // Save only when both valid AND different from what is stored.
                if (h != savedHeight || w != savedWeight) {
                    OutlinedButton(
                        onClick = { viewModel.saveHeightWeight(h, w) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (english) "Save height & weight" else "Сохранить рост и вес") }
                }
            }
        }
    }
}

/** 175.0 → "175", 81.5 → "81,5" — editable-field formatting for the stored values. */
private fun formatBmiInput(v: Double): String =
    if (v == v.toInt().toDouble()) v.toInt().toString() else "%.1f".format(v)

/**
 * SI twins for the Cyrillic units the stored entries carry («см»/«кг», owner report
 * 2026-12-07: the English UI must not show them). Units are saved as typed, so the
 * translation happens at render — old entries included; anything else passes through.
 */
private fun unitDisplay(unit: String, english: Boolean): String = when (unit) {
    "см" -> if (english) "cm" else unit
    "кг" -> if (english) "kg" else unit
    else -> unit
}

// ================================================================ Calculator tab

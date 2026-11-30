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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.HealthCatalog
import org.universalcgm.core.model.HealthEntry
import org.universalcgm.core.model.HealthMetric
import org.universalcgm.core.ui.TimeFormat
import java.util.UUID
import org.universalcgm.core.model.parseDecimal

/** The «Метрики» tab: metric cards, the rating dialog, the BMI card. */
// ================================================================ Metrics tab

@Composable
internal fun MetricsTab(viewModel: HealthViewModel, english: Boolean) {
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
internal fun HealthMetricCard(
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
internal fun BmiCard(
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
            }
        }
    }
}

// ================================================================ Calculator tab

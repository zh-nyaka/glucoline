@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.universalcgm.features.readings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.model.AlcoholAdvice
import org.universalcgm.core.model.AlcoholCatalog
import org.universalcgm.core.model.AlcoholicDrink
import java.time.Instant

/**
 * The «Алкоголь» sub-tab of Еда (owner request 2026-11-27): the popular-drinks catalog;
 * picking a drink shows a recommendation computed from ITS proof and carbs for the
 * chosen volume, with an optional insulin estimate from the carb ratio. Carbs can be
 * recorded as a meal so the chart shows them.
 */
@Composable
internal fun AlcoholTab(
    carbRatio: Double?,
    onRecord: (drink: AlcoholicDrink, carbsGrams: Double) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val english = currentLanguage(context) == "en"
    var selected by remember { mutableStateOf<AlcoholicDrink?>(null) }
    var volumeText by remember { mutableStateOf("") }

    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        items(AlcoholCatalog.all, key = { it.id }) { drink ->
            val isSelected = selected?.id == drink.id
            Card(
                onClick = {
                    selected = drink
                    volumeText = drink.defaultVolumeMl.toString()
                },
                modifier = Modifier.fillMaxWidth(),
                colors = if (isSelected) {
                    CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                } else {
                    CardDefaults.cardColors()
                },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (english) drink.nameEn else drink.name,
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    Text(
                        "${"%.1f".format(drink.abvPercent)}% · ${"%.1f".format(drink.carbsPer100Ml)} ${if (english) "g/100ml" else "г/100мл"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // The per-drink recommendation, derived from proof + carbs + volume.
        selected?.let { drink ->
            item(key = "advice") {
                val volume = volumeText.replace(',', '.').toDoubleOrNull() ?: drink.defaultVolumeMl.toDouble()
                val assessment = AlcoholAdvice.assess(drink, volume, carbRatio)
                Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider()
                    OutlinedTextField(
                        value = volumeText,
                        onValueChange = { volumeText = it },
                        label = { Text(if (english) "Volume, ml" else "Объём, мл") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (assessment.hypoRisk == AlcoholAdvice.HypoRisk.MODERATE ||
                                assessment.hypoRisk == AlcoholAdvice.HypoRisk.HIGH
                            ) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                        ),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "${"%.0f".format(assessment.carbsGrams)} ${if (english) "g carbs" else "г углеводов"} · " +
                                    "${"%.0f".format(assessment.alcoholGrams)} ${if (english) "g alcohol" else "г алкоголя"} · " +
                                    "${"%.1f".format(assessment.standardDrinks)} ${if (english) "std" else "дозы"}",
                                style = MaterialTheme.typography.labelMedium,
                            )
                            for (line in AlcoholAdvice.recommendation(assessment, english)) {
                                Text(line, style = MaterialTheme.typography.bodyMedium)
                            }
                            if (assessment.carbsGrams >= 1.0) {
                                Button(
                                    onClick = { onRecord(drink, assessment.carbsGrams) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        if (english) "Record ${"%.0f".format(assessment.carbsGrams)} g carbs"
                                        else "Записать ${"%.0f".format(assessment.carbsGrams)} г углеводов",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

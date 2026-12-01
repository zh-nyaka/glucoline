package org.universalcgm.core.ui

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.AlcoholAdvice
import org.universalcgm.core.model.AlcoholCatalog
import org.universalcgm.core.model.AlcoholicDrink
import org.universalcgm.core.model.parseDecimal

/**
 * The compact alcohol picker for the «＋ Еда» modal (owner request 2026-11-27):
 * the drink-specific recommendation card sits ON TOP (always visible while
 * adjusting), the volume field and the catalog below. Bilingual; labels are inline
 * because this is shared by modules with different resource namespaces.
 */
@Composable
fun AlcoholPickerSection(
    english: Boolean,
    carbRatio: Double?,
    onRecord: (drink: AlcoholicDrink, carbsGrams: Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selected by remember { mutableStateOf<AlcoholicDrink?>(null) }
    var volumeText by remember { mutableStateOf("") }
    val volume = volumeText.parseDecimal()
        ?: selected?.defaultVolumeMl?.toDouble()
        ?: 0.0

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The recommendation FIRST (owner request 2026-11-27: «подсказка всегда сверху»).
        selected?.let { drink ->
            val a = AlcoholAdvice.assess(drink, volume, carbRatio)
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (a.hypoRisk == AlcoholAdvice.HypoRisk.MODERATE ||
                        a.hypoRisk == AlcoholAdvice.HypoRisk.HIGH
                    ) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                ),
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "${"%.0f".format(a.carbsGrams)} ${if (english) "g carbs" else "г углеводов"} · " +
                            "${"%.0f".format(a.alcoholGrams)} ${if (english) "g alcohol" else "г алкоголя"}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    for (line in AlcoholAdvice.recommendation(a, english)) {
                        Text(line, style = MaterialTheme.typography.bodySmall)
                    }
                    if (a.carbsGrams >= 1.0) {
                        Button(
                            onClick = { onRecord(drink, a.carbsGrams) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                if (english) "Record ${"%.0f".format(a.carbsGrams)} g carbs"
                                else "Записать ${"%.0f".format(a.carbsGrams)} г углеводов",
                            )
                        }
                    }
                }
            }
        }

        OutlinedTextField(
            value = volumeText,
            onValueChange = { volumeText = it },
            label = { Text(if (english) "Volume, ml" else "Объём, мл", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )

        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 200.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            AlcoholCatalog.all.forEach { drink ->
                val isSelected = selected?.id == drink.id
                Text(
                    "${if (english) drink.nameEn else drink.name} · " +
                        "${"%.0f".format(drink.abvPercent)}% · ${"%.1f".format(drink.carbsPer100Ml)} ${if (english) "g/100ml" else "г/100мл"}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            selected = drink
                            volumeText = drink.defaultVolumeMl.toString()
                        }
                        .padding(vertical = 5.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

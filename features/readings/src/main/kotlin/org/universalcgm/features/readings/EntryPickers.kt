@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package org.universalcgm.features.readings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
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
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.unitLabel
import org.universalcgm.core.model.parseDecimal

/** Profile display name in the current app language (ru → name, en → nameEn). */
@Composable
internal fun profileDisplayName(profile: org.universalcgm.core.model.InsulinProfile): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") profile.nameEn else profile.name
}

/** Carb kind label in the current app language. */
@Composable
internal fun kindDisplayLabel(kind: org.universalcgm.core.model.CarbKind): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") kind.labelEn else kind.label
}


/**
 * The insulin dose calculator (owner request 2026-11-27): enter carbs → get units + when
 * to eat; or enter a mmol/L drop → get correction units. Uses the latest UK/ФЧИ
 * estimates or manual values.
 */
@Composable
internal fun BolusCalculatorTab(
    latestCarbRatio: Double?,
    latestIsfMgDl: Double?,
    currentGlucoseMgDl: Double?,
    trendMgDlPerMin: Double?,
    targetLowMgDl: Double,
    targetHighMgDl: Double,
    unit: org.universalcgm.core.model.GlucoseUnit,
    onCarbRatioChange: (Double) -> Unit,
    onIsfChange: (Double) -> Unit,
) {
    var carbsText by remember { mutableStateOf("") }
    var dropText by remember { mutableStateOf("") }
    var manualRatio by remember(latestCarbRatio) { mutableStateOf(latestCarbRatio?.let { "%.1f".format(it) } ?: "") }
    var manualIsf by remember(latestIsfMgDl) { mutableStateOf(latestIsfMgDl?.let { GlucoseFormat.value(it, unit) } ?: "") }

    val carbRatio = manualRatio.parseDecimal() ?: latestCarbRatio ?: 0.0
    val isfMgDl = if (manualIsf.isNotBlank()) unit.toMgDl(manualIsf.parseDecimal() ?: 0.0) else (latestIsfMgDl ?: 0.0)
    val targetMgDl = (targetLowMgDl + targetHighMgDl) / 2.0

    val foodResult = remember(carbsText, carbRatio, isfMgDl, currentGlucoseMgDl, trendMgDlPerMin, targetMgDl) {
        val carbs = carbsText.parseDecimal()
        if (carbs != null && carbs > 0 && carbRatio > 0) {
            org.universalcgm.core.model.BolusCalculator.calculate(
                carbsGrams = carbs,
                glucoseMgDl = currentGlucoseMgDl,
                carbRatioGPerUnit = carbRatio,
                isfMgDlPerUnit = isfMgDl,
                targetMgDl = targetMgDl,
                trendMgDlPerMin = trendMgDlPerMin,
            )
        } else null
    }

    val correctionResult = remember(dropText, isfMgDl) {
        val drop = dropText.parseDecimal()
        if (drop != null && drop > 0 && isfMgDl > 0) {
            org.universalcgm.core.model.BolusCalculator.correctionUnits(drop, isfMgDl)
        } else null
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.calc_title), style = MaterialTheme.typography.titleMedium)

        // UK and ФЧИ (editable, defaults from the estimators)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = manualRatio,
                onValueChange = { manualRatio = it; it.toDoubleOrNull()?.let(onCarbRatioChange) },
                label = { Text(stringResource(R.string.calc_carb_ratio)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = manualIsf,
                onValueChange = { manualIsf = it; unit.toMgDl(it.parseDecimal() ?: 0.0).let(onIsfChange) },
                label = { Text(stringResource(R.string.calc_isf, unitLabel(unit))) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
                modifier = Modifier.weight(1f),
            )
        }

        HorizontalDivider()

        // Food calculator
        Text(stringResource(R.string.calc_food_title), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = carbsText,
            onValueChange = { carbsText = it },
            label = { Text(stringResource(R.string.carbs_grams_label)) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        foodResult?.let { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "${r.units}".let { if (it.endsWith(".0")) it.dropLast(2) else it } + " ЕД",
                        style = MaterialTheme.typography.displayLarge,
                    )
                    if (r.correctionUnits > 0.5) {
                        Text(
                            stringResource(R.string.calc_food_breakdown,
                                "%.1f".format(r.foodUnits), "%.1f".format(r.correctionUnits)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(r.adviceText, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        HorizontalDivider()

        // Correction calculator
        Text(stringResource(R.string.calc_corr_title), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = dropText,
            onValueChange = { dropText = it },
            label = { Text(stringResource(R.string.calc_drop_label, unitLabel(unit))) },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        correctionResult?.let { units ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "${units}".let { if (it.endsWith(".0")) it.dropLast(2) else it } + " ЕД",
                        style = MaterialTheme.typography.displayLarge,
                    )
                }
            }
        }
    }
}

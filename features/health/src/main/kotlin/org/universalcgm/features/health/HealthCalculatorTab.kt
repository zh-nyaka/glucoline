package org.universalcgm.features.health
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.model.formatAmount
import org.universalcgm.core.ui.DecimalField

/** The «Калькулятор» tab (owner 2026-11-27): coefficients by time of day, the cycle, doses. */
@Composable
internal fun CalculatorTab(viewModel: HealthViewModel) {
    val english = currentLanguage(LocalContext.current) == "en"
    val state = rememberCalculatorState(viewModel)

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(if (english) "Dose calculator" else "Калькулятор дозы", style = MaterialTheme.typography.titleMedium)
        CoefficientsSection(state, viewModel, english)
        DawnNote(viewModel.dawn, english)
        CycleCard(viewModel.cycle, english)
        HorizontalDivider()
        FoodDoseSection(state, english)
        HorizontalDivider()
        CorrectionSection(state, english)
        HorizontalDivider()
        FatProteinSection(state, english)
    }
}

@Composable
private fun FoodDoseSection(state: CalculatorState, english: Boolean) {
    Text(if (english) "For food" else "На еду", style = MaterialTheme.typography.titleSmall)
    DecimalField(
        value = state.carbsText,
        onValueChange = { state.carbsText = it },
        label = if (english) "Carbs, g" else "Углеводы, г",
        modifier = Modifier.fillMaxWidth(),
    )
    state.foodDose?.let { r ->
        DoseCard(r.units, english) { Text(r.adviceText, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
private fun CorrectionSection(state: CalculatorState, english: Boolean) {
    Text(if (english) "Correction" else "Коррекция", style = MaterialTheme.typography.titleSmall)
    DecimalField(
        value = state.dropText,
        onValueChange = { state.dropText = it },
        label = if (english) "Drop by, mmol/L" else "Снизить на, ммоль/л",
        modifier = Modifier.fillMaxWidth(),
    )
    state.correctionUnits?.let { DoseCard(it, english) }
}

/** Owner request 2026-11-27: the FPU formula — insulin for protein & fat. */
@Composable
private fun FatProteinSection(state: CalculatorState, english: Boolean) {
    Text(if (english) "Protein & fat (FPU)" else "Белки и жиры (FPU)", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DecimalField(
            value = state.proteinText,
            onValueChange = { state.proteinText = it },
            label = if (english) "Protein, g" else "Белки, г",
            modifier = Modifier.weight(1f),
        )
        DecimalField(
            value = state.fatText,
            onValueChange = { state.fatText = it },
            label = if (english) "Fat, g" else "Жиры, г",
            modifier = Modifier.weight(1f),
        )
    }
    val d = state.fatProtein ?: return
    val fpu = "%.1f".format(d.fpu)
    DoseCard(d.units, english, prefix = "+", suffix = if (english) " after ${d.afterHours} h" else " через ${d.afterHours} ч") {
        Text(
            if (english) {
                "≈${"%.0f".format(d.hiddenCarbsGrams)} g late carbs · extended over ${d.durationHours} h (FPU $fpu)"
            } else {
                "≈${"%.0f".format(d.hiddenCarbsGrams)} г поздних углеводов · продлённо за ${d.durationHours} ч (FPU $fpu)"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A result card with the dose in large type and optional details below. */
@Composable
private fun DoseCard(
    units: Double,
    english: Boolean,
    prefix: String = "",
    suffix: String = "",
    details: @Composable () -> Unit = {},
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "$prefix${formatAmount(units)} ${if (english) "U" else "ЕД"}$suffix",
                style = MaterialTheme.typography.headlineLarge,
            )
            details()
        }
    }
}

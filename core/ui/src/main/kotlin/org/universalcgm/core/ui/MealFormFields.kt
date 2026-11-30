package org.universalcgm.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.FatProteinInsulin
import org.universalcgm.core.model.FoodCatalog
import org.universalcgm.core.model.formatAmount

/** The FPU подсказка — always on top of the meal form (owner request 2026-11-27). */
@Composable
fun FatProteinHint(state: MealFormState, carbRatio: Double?, english: Boolean) {
    val d = FatProteinInsulin.compute(state.protein, state.fat, carbRatio) ?: return
    val us = formatAmount(d.units)
    val late = "%.0f".format(d.hiddenCarbsGrams)
    Text(
        if (english) {
            "Protein & fat: +$us U after ${d.afterHours} h (≈$late g late carbs, extended over ${d.durationHours} h)"
        } else {
            "Белки и жиры: +$us ЕД через ${d.afterHours} ч (≈$late г поздних углеводов, продлённо за ${d.durationHours} ч)"
        },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}

@Composable
fun CarbsAmountField(state: MealFormState) {
    DecimalField(
        value = state.carbsText,
        onValueChange = state::onCarbsChange,
        label = stringResource(R.string.carbs_grams_label),
        isError = state.error,
        modifier = Modifier.fillMaxWidth(),
    )
    if (state.error) {
        Text(
            stringResource(R.string.carbs_grams_invalid),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** Protein & fat are HIDDEN by default; the checkbox (or a second-injection food) reveals them. */
@Composable
fun MacrosSection(state: MealFormState) {
    CheckboxRow(
        checked = state.showMacros,
        label = stringResource(R.string.carbs_show_macros),
        onCheckedChange = { state.showMacros = it },
    )
    if (!state.showMacros) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DecimalField(
            value = state.proteinText,
            onValueChange = { state.proteinText = it },
            label = stringResource(R.string.carbs_protein_label),
            modifier = Modifier.weight(1f),
        )
        DecimalField(
            value = state.fatText,
            onValueChange = { state.fatText = it },
            label = stringResource(R.string.carbs_fat_label),
            modifier = Modifier.weight(1f),
        )
    }
}

/** The absorption-speed radios plus the per-speed advice (owner's video, 2026-11-27). */
@Composable
fun CarbKindSelector(state: MealFormState, english: Boolean) {
    CarbKind.entries.forEach { k ->
        Row(
            Modifier
                .fillMaxWidth()
                .selectable(selected = state.kind == k, role = Role.RadioButton, onClick = { state.selectKind(k) }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = state.kind == k, onClick = null)
            Text(
                if (english) k.labelEn else k.label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
    Text(
        stringResource(
            when (state.kind) {
                CarbKind.FAST -> R.string.carbs_hint_fast
                CarbKind.MEDIUM -> R.string.carbs_hint_medium
                CarbKind.SLOW -> R.string.carbs_hint_slow
            },
        ),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp),
    )
}

/** The common-foods list; picking one sets the speed and fills protein/fat. */
@Composable
fun FoodCatalogPicker(state: MealFormState, english: Boolean, modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.carbs_food_hint),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
    Column(modifier) {
        FoodCatalog.all.forEach { food ->
            val selected = state.foodName == food.name
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(selected = selected, role = Role.Button, onClick = { state.selectFood(food) })
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (english) food.nameEn else food.name,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                if (FoodCatalog.isFatProteinFood(food)) {
                    Text(
                        if (english) "P+F" else "БЖ",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }
    }
}

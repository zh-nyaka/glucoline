package org.universalcgm.features.readings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.universalcgm.core.database.currentLanguage
import org.universalcgm.core.model.AlcoholicDrink
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.ui.AlcoholPickerSection
import org.universalcgm.core.ui.CarbKindSelector
import org.universalcgm.core.ui.CarbsAmountField
import org.universalcgm.core.ui.DatePickerHost
import org.universalcgm.core.ui.DialogTabs
import org.universalcgm.core.ui.DialogTitle
import org.universalcgm.core.ui.FatProteinHint
import org.universalcgm.core.ui.FoodCatalogPicker
import org.universalcgm.core.ui.MacrosSection
import org.universalcgm.core.ui.TimePickerHost
import org.universalcgm.core.ui.rememberMealFormState
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/** The meal editor of the «Еда» tab (owner 2026-11-26): carbs, kind, food, time. */
@Composable
internal fun MealEditorDialog(
    existing: CarbMeal?,
    carbRatio: Double? = null,
    onSave: (existingId: UUID?, carbs: Double, kind: CarbKind, foodName: String?, at: Instant, protein: Double, fat: Double) -> Unit,
    onRecordAlcohol: (drink: AlcoholicDrink, carbsGrams: Double) -> Unit = { _, _ -> },
    onDismiss: () -> Unit,
    onDelete: ((UUID) -> Unit)? = null,
) {
    val english = currentLanguage(LocalContext.current) == "en"
    val form = rememberMealFormState(existing)
    val eatenAt = existing?.eatenAt?.atZone(ZoneId.systemDefault())
    var tab by remember { mutableStateOf(0) }
    var date by remember { mutableStateOf(eatenAt?.toLocalDate() ?: LocalDate.now()) }
    var time by remember { mutableStateOf(eatenAt?.toLocalTime() ?: LocalTime.now().withSecond(0).withNano(0)) }
    var showDate by remember { mutableStateOf(false) }
    var showTime by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            DialogTitle(
                stringResource(if (existing == null) R.string.carbs_add_button else R.string.carbs_edit_title),
                onDismiss,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                // Owner request 2026-11-27: Еда | Алкоголь tabs live in the modal.
                DialogTabs(
                    labels = listOf(stringResource(R.string.tab_meals), stringResource(R.string.tab_alcohol)),
                    selected = tab,
                    onSelect = { tab = it },
                )
                if (tab == 1) {
                    AlcoholPickerSection(
                        english = english,
                        carbRatio = carbRatio,
                        onRecord = onRecordAlcohol,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    return@Column
                }
                FatProteinHint(form, carbRatio, english)
                CarbsAmountField(form)
                MacrosSection(form)
                // Owner request 2026-11-26: date and time stacked one under another.
                OutlinedButton(onClick = { showDate = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.editor_date, date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))))
                }
                OutlinedButton(onClick = { showTime = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.editor_time, time.format(DateTimeFormatter.ofPattern("HH:mm"))))
                }
                CarbKindSelector(form, english)
                FoodCatalogPicker(
                    form,
                    english,
                    Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = {
            Row {
                Button(onClick = {
                    val carbs = form.validCarbsOrNull() ?: return@Button
                    val at = date.atTime(time).atZone(ZoneId.systemDefault()).toInstant()
                    onSave(existing?.id, carbs, form.kind, form.foodName, at, form.protein, form.fat)
                }) { Text(stringResource(R.string.editor_save)) }
                existing?.let { e ->
                    TextButton(onClick = { onDelete?.invoke(e.id) }) { Text(stringResource(R.string.editor_delete)) }
                }
            }
        },
    )

    if (showDate) {
        DatePickerHost(initial = date) { d -> date = d; showDate = false }
    }
    if (showTime) {
        TimePickerHost(initial = time) { t -> time = t; showTime = false }
    }
}

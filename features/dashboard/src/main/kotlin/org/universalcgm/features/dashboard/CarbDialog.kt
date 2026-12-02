package org.universalcgm.features.dashboard
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import org.universalcgm.core.ui.AlcoholPickerSection
import org.universalcgm.core.ui.CarbKindSelector
import org.universalcgm.core.ui.CarbsAmountField
import org.universalcgm.core.ui.CheckboxRow
import org.universalcgm.core.ui.DatePickerHost
import org.universalcgm.core.ui.DialogTabs
import org.universalcgm.core.ui.DialogTitle
import org.universalcgm.core.ui.FatProteinHint
import org.universalcgm.core.ui.FoodCatalogPicker
import org.universalcgm.core.ui.MacrosSection
import org.universalcgm.core.ui.TimePickerHost
import org.universalcgm.core.ui.rememberMealFormState
import java.time.Instant
import org.universalcgm.core.model.formatAmount
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val HH_MM = DateTimeFormatter.ofPattern("HH:mm")

/**
 * Records a meal (owner 2026-11-26): carbs, the speed selection, the common-foods
 * hints. Owner request 2026-11-27: Еда | Алкоголь tabs INSIDE the modal; the FPU
 * подсказка always sits on top; protein & fat inputs are hidden by default and
 * revealed by the checkbox or by picking a food that needs a second injection.
 */
@Composable
internal fun CarbDialog(
    carbRatio: Double?,
    /** Bolus→meal wait per carb speed from the current advice (owner 2026-11-30). */
    mealWaits: Map<CarbKind, Int>? = null,
    /** «Когда есть» (owner request 2026-12-02): bolus now → eat in, per speed. */
    mealWaitsNow: Map<CarbKind, Int>? = null,
    /** The bolus of the last 90 min — «when to eat» counts from it. */
    recentBolus: org.universalcgm.core.model.InsulinDose? = null,
    onSave: (carbsGrams: Double, kind: CarbKind, foodName: String?, at: Instant?, protein: Double, fat: Double) -> Unit,
    onRecordAlcohol: (drink: AlcoholicDrink, carbsGrams: Double) -> Unit,
    onDismiss: () -> Unit,
) {
    val english = currentLanguage(LocalContext.current) == "en"
    val form = rememberMealFormState()
    var tab by remember { mutableStateOf(0) }
    var useNow by remember { mutableStateOf(true) }
    var dateState by remember { mutableStateOf(LocalDate.now()) }
    var timeState by remember { mutableStateOf(LocalTime.now().truncatedTo(ChronoUnit.MINUTES)) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DialogTitle(stringResource(R.string.carbs_add_button), onDismiss) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                DialogTabs(
                    labels = listOf(stringResource(R.string.carbs_food_tab), stringResource(R.string.carbs_alcohol_tab)),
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
                if (useNow && mealWaitsNow != null) {
                    if (recentBolus != null) {
                        org.universalcgm.core.ui.MealTimingLine(
                            (if (english) "Shot ${formatAmount(recentBolus.units)} U at " else "Укол ${formatAmount(recentBolus.units)} ЕД в ") +
                                org.universalcgm.core.ui.TimeFormat.time(recentBolus.injectedAt) + (if (english) " — eat:" else " — есть:"),
                            mealWaitsNow, recentBolus.injectedAt, english,
                        )
                    } else {
                        org.universalcgm.core.ui.MealTimingLine(
                            if (english) "Injecting now — eat:" else "Если колоть сейчас — есть:",
                            mealWaitsNow, Instant.now(), english,
                        )
                    }
                }
                // Owner request 2026-11-26: peak and end as CLOCK TIMES for the meal time.
                val eatAt = if (useNow) LocalTime.now() else timeState
                Text(
                    stringResource(
                        R.string.carbs_timing,
                        eatAt.plusMinutes(form.kind.peakMinutes.toLong()).format(HH_MM),
                        eatAt.plusMinutes(form.kind.durationMinutes.toLong()).format(HH_MM),
                        form.kind.durationMinutes / 60,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MacrosSection(form)
                // Owner request 2026-11-28: «галочки в модалке + Еда — друг под другом» —
                // both checkbox rows are full-width toggleables, so they line up.
                CheckboxRow(
                    checked = !useNow,
                    label = stringResource(R.string.insulin_other_time),
                    onCheckedChange = { useNow = !it },
                )
                // Owner request 2026-11-26: time via PICKERS.
                if (!useNow) {
                    OutlinedButton(onClick = { showDatePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_date, dateState.format(DateTimeFormatter.ofPattern("dd.MM.yyyy"))))
                    }
                    OutlinedButton(onClick = { showTimePicker = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.editor_time, timeState.format(HH_MM)))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.carbs_speed_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    CarbKindSelector(form, english, mealWaits.takeIf { useNow })
                    FoodCatalogPicker(form, english)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val carbs = form.validCarbsOrNull() ?: return@TextButton
                val at = if (useNow) null else dateState.atTime(timeState).atZone(ZoneId.systemDefault()).toInstant()
                onSave(carbs, form.kind, form.foodName, at, form.protein, form.fat)
            }) { Text(stringResource(R.string.insulin_save)) }
        },
    )

    if (showDatePicker) {
        DatePickerHost(initial = dateState) { d -> dateState = d; showDatePicker = false }
    }
    if (showTimePicker) {
        TimePickerHost(initial = timeState) { t -> timeState = t; showTimePicker = false }
    }
}

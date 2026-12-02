package org.universalcgm.features.settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * The «Инсулин» section of Настройки (owner 2026-11-26): default bolus/basal pickers,
 * per-kind dialogs.
 */
@Composable
internal fun InsulinSection(selection: org.universalcgm.core.database.InsulinSelectionStore) {
    Section(stringResource(R.string.insulin_title))
    var bolusId by remember { mutableStateOf(selection.bolusId()) }
    var basalId by remember { mutableStateOf(selection.basalId()) }
    InsulinPickerRow(
        label = stringResource(R.string.insulin_bolus),
        profileId = bolusId,
        options = org.universalcgm.core.model.InsulinCatalog.bolusOptions(),
        onPick = {
            bolusId = it
            selection.setBolusId(it)
        },
    )
    InsulinPickerRow(
        label = stringResource(R.string.insulin_basal),
        profileId = basalId,
        options = org.universalcgm.core.model.InsulinCatalog.basalOptions(),
        onPick = {
            basalId = it
            selection.setBasalId(it)
        },
    )
    // Owner 2026-12-02: «0.5 единицы невозможно уколоть, у шприца шаг 1 ед».
    var step by remember { mutableStateOf(selection.doseStep()) }
    Text(stringResource(R.string.insulin_dose_step), style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.selectableGroup()) {
        listOf(1.0 to R.string.insulin_dose_step_1, 0.5 to R.string.insulin_dose_step_half).forEach { (units, label) ->
            Row(
                Modifier.selectable(selected = step == units, role = Role.RadioButton, onClick = {
                    step = units
                    selection.setDoseStep(units)
                }).padding(end = 16.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = step == units, onClick = null)
                Text(stringResource(label), modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** Insulin/carb curves ON the glucose chart or in lanes below it — a «График» setting. */
@Composable
internal fun MergeChartsSwitch(selection: org.universalcgm.core.database.InsulinSelectionStore) {
    var merge by remember { mutableStateOf(selection.mergeCharts()) }
    Row(
        Modifier.fillMaxWidth().toggleable(
            value = merge,
            role = Role.Switch,
            onValueChange = {
                merge = it
                selection.setMergeCharts(it)
            },
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.insulin_merge_charts), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = merge, onCheckedChange = null, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
internal fun InsulinPickerRow(
    label: String,
    profileId: String?,
    options: List<org.universalcgm.core.model.InsulinProfile>,
    onPick: (String?) -> Unit,
) {
    val context = LocalContext.current
    // Owner request 2026-11-28: «названия инсулинов — на выбранном языке» — this picker
    // was the only one still showing the Russian names in English mode.
    val english = org.universalcgm.core.database.currentLanguage(context) == "en"
    fun name(profile: org.universalcgm.core.model.InsulinProfile): String =
        if (english) profile.nameEn else profile.name
    val current = profileId?.let { org.universalcgm.core.model.InsulinCatalog.byId(it) }
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = false, onClick = { open = true })
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            current?.let { name(it) } ?: stringResource(R.string.insulin_not_selected),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    options.forEach { profile ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = profileId == profile.id,
                                    role = Role.RadioButton,
                                    onClick = {
                                        onPick(profile.id)
                                        open = false
                                    },
                                )
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = profileId == profile.id, onClick = null)
                            org.universalcgm.core.ui.ColorDot(org.universalcgm.core.ui.TreatmentColors.insulin(profile), Modifier.padding(start = 8.dp))
                            Text(name(profile), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(R.string.insulin_dialog_close)) }
            },
        )
    }
}

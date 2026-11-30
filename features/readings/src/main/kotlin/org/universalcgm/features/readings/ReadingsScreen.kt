@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.universalcgm.features.readings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.ScreenScaffold
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.unitLabel
import java.time.Instant

@Composable
fun ReadingsScreen(viewModel: ReadingsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val editor by viewModel.editor.collectAsStateWithLifecycle()
    val pendingDelete by viewModel.pendingDelete.collectAsStateWithLifecycle()
    // Owner request 2026-11-26: data tabs — glucose, CGM (Bluetooth), insulin, meals and
    // the carb-ratio calculator.
    var tab by rememberSaveable { mutableStateOf(0) }
    var insulinEditorFor by remember { mutableStateOf<org.universalcgm.core.model.InsulinDose?>(null) }
    var insulinEditorOpen by remember { mutableStateOf(false) }
    var mealEditorFor by remember { mutableStateOf<org.universalcgm.core.model.CarbMeal?>(null) }
    var mealEditorOpen by remember { mutableStateOf(false) }

    ScreenScaffold(
        title = stringResource(R.string.readings_title),
        floatingActionButton = {
            val label = stringResource(
                when (tab) {
                    0 -> R.string.readings_add
                    1 -> R.string.tab_insulin
                    2 -> R.string.tab_meals
                    else -> R.string.readings_add
                },
            )
            if (tab == 0 || tab == 1 || tab == 2) {
                ExtendedFloatingActionButton(
                    onClick = {
                        when (tab) {
                            0 -> viewModel.openNew()
                            1 -> {
                                insulinEditorFor = null
                                insulinEditorOpen = true
                            }
                            2 -> {
                                mealEditorFor = null
                                mealEditorOpen = true
                            }
                        }
                    },
                    modifier = Modifier.semantics { contentDescription = label },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text(label) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            TabRow(selectedTabIndex = tab) {
                // Owner request 2026-11-26: ALL glucose (manual + CGM) in one tab.
                listOf(
                    R.string.tab_glucose,
                    R.string.tab_insulin,
                    R.string.tab_meals,
                ).forEachIndexed { i, res ->
                    Tab(
                        selected = tab == i,
                        onClick = { tab = i },
                        text = { Text(stringResource(res), maxLines = 1) },
                    )
                }
            }
            when (tab) {
                0 -> GlucoseTab(state, onQueryChange = viewModel::setQuery, onEdit = viewModel::openEdit)
                1 -> InsulinTab(state.doses, onEdit = { dose ->
                    insulinEditorFor = dose
                    insulinEditorOpen = true
                })
                2 -> MealsTab(state.meals) { meal ->
                    mealEditorFor = meal
                    mealEditorOpen = true
                }

            }
        }
    }

    editor?.let { EditorDialog(it, state.unit, viewModel) }
    // When the editor closes, don't let focus fall back into the search field (pops the keyboard).
    val focusManager = LocalFocusManager.current
    LaunchedEffect(editor == null) { if (editor == null) focusManager.clearFocus() }

    pendingDelete?.let { m ->
        AlertDialog(
            onDismissRequest = viewModel::cancelDelete,
            title = { Text(stringResource(R.string.delete_title)) },
            text = {
                Text(stringResource(R.string.delete_body, GlucoseFormat.value(m.valueMgDl, state.unit), unitLabel(state.unit), TimeFormat.dateTime(m.measuredAt)))
            },
            confirmButton = { TextButton(onClick = viewModel::confirmDelete) { Text(stringResource(R.string.editor_delete)) } },
            dismissButton = { TextButton(onClick = viewModel::cancelDelete) { Text(stringResource(R.string.editor_cancel)) } },
        )
    }

    if (insulinEditorOpen) {
        InsulinEditorDialog(
            existing = insulinEditorFor,
            defaultProfileId = null,
            onSave = { existingId, profileId, units, at ->
                viewModel.saveInsulinDose(existingId, profileId, units, at)
                insulinEditorOpen = false
            },
            onDismiss = { insulinEditorOpen = false },
            onDelete = { id ->
                viewModel.deleteInsulinDose(id)
                insulinEditorOpen = false
            },
        )
    }
    if (mealEditorOpen) {
        val editorContext = androidx.compose.ui.platform.LocalContext.current
        MealEditorDialog(
            existing = mealEditorFor,
            carbRatio = viewModel.latestCarbRatio(),
            onSave = { existingId, carbs, kind, foodName, at, protein, fat ->
                viewModel.saveCarbMeal(existingId, carbs, kind, foodName, at, protein, fat)
                mealEditorOpen = false
            },
            onRecordAlcohol = { drink, carbs ->
                viewModel.saveCarbMeal(
                    null, carbs, drink.kind,
                    if (org.universalcgm.core.database.currentLanguage(editorContext) == "en") drink.nameEn else drink.name,
                    Instant.now(),
                )
                mealEditorOpen = false
            },
            onDismiss = { mealEditorOpen = false },
            onDelete = { id ->
                viewModel.deleteCarbMeal(id)
                mealEditorOpen = false
            },
        )
    }
}

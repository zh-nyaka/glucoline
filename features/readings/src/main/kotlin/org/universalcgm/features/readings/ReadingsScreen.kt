@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package org.universalcgm.features.readings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.universalcgm.core.model.CarbKind
import org.universalcgm.core.model.InsulinCatalog
import org.universalcgm.core.model.Workout
import org.universalcgm.core.model.WorkoutType
import org.universalcgm.core.ui.ColorDot
import org.universalcgm.core.ui.FirstTimeHint
import org.universalcgm.core.ui.GlucoseFormat
import org.universalcgm.core.ui.ScreenScaffold
import org.universalcgm.core.ui.TimeFormat
import org.universalcgm.core.ui.TreatmentColors
import org.universalcgm.core.ui.unitLabel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What the «Добавить» button opens. */
private enum class NewEntry { GLUCOSE, INSULIN, MEAL, WORKOUT }

/**
 * «Журнал» (owner request 2026-11-30): ONE feed of everything recorded, grouped by day,
 * with filter chips instead of tabs. Tap a row to edit or delete it; «Добавить» records
 * a new entry of the filtered kind (or asks which kind under «Все»).
 */
@Composable
fun ReadingsScreen(viewModel: ReadingsViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val editor by viewModel.editor.collectAsStateWithLifecycle()
    val pendingDelete by viewModel.pendingDelete.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(JournalFilter.ALL) }
    var insulinEditorFor by remember { mutableStateOf<org.universalcgm.core.model.InsulinDose?>(null) }
    var insulinEditorOpen by remember { mutableStateOf(false) }
    var mealEditorFor by remember { mutableStateOf<org.universalcgm.core.model.CarbMeal?>(null) }
    var mealEditorOpen by remember { mutableStateOf(false) }
    var workoutEditor by remember { mutableStateOf<Pair<Workout, Boolean>?>(null) }

    fun startNew(kind: NewEntry) {
        when (kind) {
            NewEntry.GLUCOSE -> viewModel.openNew()
            NewEntry.INSULIN -> { insulinEditorFor = null; insulinEditorOpen = true }
            NewEntry.MEAL -> { mealEditorFor = null; mealEditorOpen = true }
            NewEntry.WORKOUT -> workoutEditor = Workout(WorkoutType.CARDIO, Instant.now(), 60) to true
        }
    }

    ScreenScaffold(
        title = stringResource(R.string.readings_title),
        floatingActionButton = { AddButton(filter, ::startNew) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            FilterRow(filter) { filter = it }
            FirstTimeHint("journal", stringResource(R.string.journal_hint), Modifier.padding(horizontal = 16.dp))
            if (filter == JournalFilter.GLUCOSE) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = viewModel::setQuery,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    label = { Text(stringResource(R.string.readings_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            val entries = remember(state, filter) { Journal.entries(state, filter) }
            if (entries.isEmpty()) {
                Text(stringResource(emptyText(filter, state.query.isNotBlank())), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            }
            val now = remember(state) { Instant.now() }
            LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                var lastDate: LocalDate? = null
                for (e in entries) {
                    val date = e.at.atZone(ZoneId.systemDefault()).toLocalDate()
                    if (date != lastDate) {
                        lastDate = date
                        item(key = "h$date") {
                            Text(
                                TimeFormat.date(e.at),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                            )
                        }
                    }
                    item(key = e.key) {
                        JournalRow(e, state.unit, now) {
                            when (e) {
                                is JournalEntry.Glucose -> viewModel.openEdit(e.measurement)
                                is JournalEntry.Insulin -> { insulinEditorFor = e.dose; insulinEditorOpen = true }
                                is JournalEntry.Meal -> { mealEditorFor = e.meal; mealEditorOpen = true }
                                is JournalEntry.Training -> workoutEditor = e.workout to false
                            }
                        }
                    }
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
    workoutEditor?.let { (workout, isNew) ->
        WorkoutEditorDialog(
            existing = workout,
            isNew = isNew,
            onSave = { edited ->
                viewModel.saveWorkout(edited)
                workoutEditor = null
            },
            onDismiss = { workoutEditor = null },
            onDelete = { id ->
                viewModel.deleteWorkout(id)
                workoutEditor = null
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

@OptIn(ExperimentalLayoutApi::class)
/** Все · Глюкоза · Инсулин · Еда · Тренировки — each chip with the colors it stands for. */
@Composable
private fun FilterRow(selected: JournalFilter, onSelect: (JournalFilter) -> Unit) {
    val glucose = MaterialTheme.colorScheme.primary
    val workout = MaterialTheme.colorScheme.tertiary
    val shortInsulin = TreatmentColors.insulin(InsulinCatalog.byId("aspart")!!)
    val longInsulin = TreatmentColors.insulin(InsulinCatalog.byId("lantus")!!)
    // Wraps instead of scrolling off the right edge (2026-11-30: «ничего не должно
    // упираться в край экрана»).
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        JournalFilter.entries.forEach { f ->
            val dots: List<Color> = when (f) {
                JournalFilter.ALL -> emptyList()
                JournalFilter.GLUCOSE -> listOf(glucose)
                JournalFilter.INSULIN -> listOf(shortInsulin, longInsulin)
                JournalFilter.MEALS -> CarbKind.entries.map(TreatmentColors::carbs)
                JournalFilter.WORKOUTS -> listOf(workout)
            }
            FilterChip(
                selected = selected == f,
                onClick = { onSelect(f) },
                label = { Text(stringResource(filterLabel(f))) },
                leadingIcon = if (dots.isEmpty()) null else {
                    { Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) { dots.forEach { ColorDot(it, size = 8.dp) } } }
                },
            )
        }
    }
}

/** «Добавить»: under a kind filter it adds that kind; under «Все» it asks which. */
@Composable
private fun AddButton(filter: JournalFilter, onAdd: (NewEntry) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val label = stringResource(R.string.readings_add)
    Box {
        ExtendedFloatingActionButton(
            onClick = {
                when (filter) {
                    JournalFilter.ALL -> menu = true
                    JournalFilter.GLUCOSE -> onAdd(NewEntry.GLUCOSE)
                    JournalFilter.INSULIN -> onAdd(NewEntry.INSULIN)
                    JournalFilter.MEALS -> onAdd(NewEntry.MEAL)
                    JournalFilter.WORKOUTS -> onAdd(NewEntry.WORKOUT)
                }
            },
            modifier = Modifier.semantics { contentDescription = label },
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text(label) },
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            listOf(
                NewEntry.GLUCOSE to R.string.add_meter,
                NewEntry.INSULIN to R.string.add_insulin,
                NewEntry.MEAL to R.string.add_meal,
                NewEntry.WORKOUT to R.string.add_workout,
            ).forEach { (kind, res) ->
                DropdownMenuItem(text = { Text(stringResource(res)) }, onClick = { menu = false; onAdd(kind) })
            }
        }
    }
}

private fun filterLabel(f: JournalFilter): Int = when (f) {
    JournalFilter.ALL -> R.string.filter_all
    JournalFilter.GLUCOSE -> R.string.tab_glucose
    JournalFilter.INSULIN -> R.string.tab_insulin
    JournalFilter.MEALS -> R.string.tab_meals
    JournalFilter.WORKOUTS -> R.string.tab_workouts
}

private fun emptyText(f: JournalFilter, searching: Boolean): Int = when (f) {
    JournalFilter.ALL -> R.string.journal_empty
    JournalFilter.GLUCOSE -> if (searching) R.string.readings_no_matches else R.string.readings_empty
    JournalFilter.INSULIN -> R.string.tab_insulin_empty
    JournalFilter.MEALS -> R.string.tab_meals_empty
    JournalFilter.WORKOUTS -> R.string.tab_workouts_empty
}

package org.universalcgm.features.readings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.database.calculatorTargetMgDl
import org.universalcgm.core.model.CoefficientEstimates
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.ui.GlucoseFormat
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class ReadingsViewModel(
    private val repository: MeasurementRepository,
    settings: SettingsRepository,
    private val clock: Clock,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val locale: () -> Locale = { Locale.getDefault() },
    /**
     * Called with the mg/dL value of every NEWLY SAVED finger-stick entry (owner request
     * 2026-11-26: "любое значение с глюкометра считать калибровкой"). Research builds
     * turn it into a calibration pair; the standard build passes nothing.
     */
    private val onMeterSaved: ((Double) -> Unit)? = null,
    /** Insulin doses for the Инсулин tab (owner request 2026-11-26). */
    private val insulinDoses: org.universalcgm.core.database.InsulinDoseRepository? = null,
    /** Carb meals for the Еда tab. */
    private val carbMeals: org.universalcgm.core.database.CarbMealRepository? = null,
    /** Workouts for the Тренировки tab (owner request 2026-11-30: delete + change time). */
    private val workouts: org.universalcgm.core.database.WorkoutRepository? = null,
    /** The bolus / basal insulin chosen in Настройки — «not that insulin» is a suspect. */
    private val chosenInsulins: () -> Pair<String?, String?> = { null to null },
) : ViewModel() {
    private val query = MutableStateFlow("")
    private val unit = settings.settings.map { it.unit }

    private val entries = combine(
        insulinDoses?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()),
        carbMeals?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()),
        workouts?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()),
    ) { doses, meals, workoutList -> Triple(doses, meals, workoutList) }

    val state: StateFlow<ReadingsUiState> = combine(
        repository.observeAll(),
        query,
        unit,
        entries,
    ) { all, q, u, (doses, meals, workoutList) ->
        ReadingsUiState(
            unit = u, query = q, items = all.filter { matches(it, q, u) }, totalCount = all.size,
            cgm = all.filter { it.sourceType == MeasurementSource.CGM },
            manual = all.filter { it.sourceType != MeasurementSource.CGM },
            doses = doses.sortedByDescending { it.injectedAt },
            meals = meals.sortedByDescending { it.eatenAt },
            workouts = workoutList.sortedByDescending { it.at },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReadingsUiState())



    /**
     * Records that look wrong, by id, with the reasons (owner request 2026-12-01: red in
     * the Журнал) — [org.universalcgm.core.model.SuspiciousRecords], off the main thread.
     */
    val suspicious: StateFlow<Map<java.util.UUID, List<String>>> = combine(
        repository.observeAll(),
        entries,
        settings.settings,
    ) { all, (doses, meals, _), s ->
        val now = clock.instant()
        val isf = org.universalcgm.core.model.InsulinSensitivityEstimator.estimate(doses, meals, all, now).medianIsfMgDl
            ?: org.universalcgm.core.model.CoefficientEstimates.isf1800(doses, now)
        val (bolus, basal) = chosenInsulins()
        org.universalcgm.core.model.SuspiciousRecords.find(
            all, meals, doses, isf, s.calculatorTargetMgDl, bolus, basal, now, english = locale().language == "en",
        ).mapValues { (_, flags) -> flags.map { it.text } }
    }.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _editor = MutableStateFlow<EditorState?>(null)
    val editor: StateFlow<EditorState?> = _editor.asStateFlow()

    private val _pendingDelete = MutableStateFlow<Measurement?>(null)
    val pendingDelete: StateFlow<Measurement?> = _pendingDelete.asStateFlow()

    fun setQuery(q: String) {
        query.value = q
    }

    fun openNew() {
        val now = clock.instant().atZone(zone())
        _editor.value = EditorState(null, "", "", now.toLocalDate(), now.toLocalTime().withSecond(0).withNano(0), "")
    }

    fun openEdit(m: Measurement) {
        val at = m.measuredAt.atZone(zone())
        val text = GlucoseFormat.editable(m.valueMgDl, state.value.unit, locale())
        _editor.value = EditorState(m, text, text, at.toLocalDate(), at.toLocalTime(), m.note.orEmpty())
    }

    fun updateEditor(transform: (EditorState) -> EditorState) {
        _editor.update { it?.let(transform)?.copy(valueError = null, timeError = null, noteError = null) }
    }

    fun closeEditor() {
        _editor.value = null
    }

    fun save() {
        val current = _editor.value ?: return
        when (val r = ManualEntryValidator.validate(current, state.value.unit, clock.instant(), zone())) {
            is ManualEntryValidator.Result.Invalid -> _editor.value = r.state
            is ManualEntryValidator.Result.Valid -> viewModelScope.launch {
                repository.save(r.measurement)
                // Owner request 2026-11-26: every NEW meter reading is a calibration
                // candidate (edits never recalibrate — only fresh entries).
                if (r.measurement.sourceType == MeasurementSource.MANUAL_METER && current.existing == null) {
                    onMeterSaved?.invoke(r.measurement.valueMgDl)
                }
                _editor.value = null
            }
        }
    }

    fun requestDelete(m: Measurement) {
        _pendingDelete.value = m
    }

    // ---------------------------------------------------------------- insulin & meals

    /** Upsert a dose: a non-null [existing] id means edit (owner: данные редактируемы). */
    fun saveInsulinDose(existing: java.util.UUID?, profileId: String, units: Double, at: java.time.Instant) {
        val repo = insulinDoses ?: return
        viewModelScope.launch {
            repo.save(
                org.universalcgm.core.model.InsulinDose(
                    id = existing ?: java.util.UUID.randomUUID(),
                    injectedAt = at,
                    profileId = profileId,
                    units = units,
                ),
            )
        }
    }

    fun deleteInsulinDose(id: java.util.UUID) {
        val repo = insulinDoses ?: return
        viewModelScope.launch { repo.delete(id) }
    }

    fun saveCarbMeal(
        existing: java.util.UUID?,
        carbs: Double,
        kind: org.universalcgm.core.model.CarbKind,
        foodName: String?,
        at: java.time.Instant,
        protein: Double = 0.0,
        fat: Double = 0.0,
    ) {
        val repo = carbMeals ?: return
        viewModelScope.launch {
            repo.save(
                org.universalcgm.core.model.CarbMeal(
                    id = existing ?: java.util.UUID.randomUUID(),
                    eatenAt = at,
                    carbsGrams = carbs,
                    kind = kind,
                    foodName = foodName,
                    proteinGrams = protein,
                    fatGrams = fat,
                ),
            )
        }
    }

    fun deleteCarbMeal(id: java.util.UUID) {
        val repo = carbMeals ?: return
        viewModelScope.launch { repo.delete(id) }
    }

    /** Upsert an edited workout (same id = the existing row is replaced). */
    fun saveWorkout(workout: org.universalcgm.core.model.Workout) {
        val repo = workouts ?: return
        viewModelScope.launch { repo.save(workout) }
    }

    fun deleteWorkout(id: java.util.UUID) {
        val repo = workouts ?: return
        viewModelScope.launch { repo.delete(id) }
    }

    /**
     * Deletes the given feed rows at once — the day-header «delete this day» (owner request
     * 2026-12-01). The screen passes exactly what it showed under that date.
     */
    fun deleteEntries(entries: List<JournalEntry>) {
        viewModelScope.launch {
            for (e in entries) when (e) {
                is JournalEntry.Glucose -> repository.delete(e.measurement.id)
                is JournalEntry.Insulin -> insulinDoses?.delete(e.dose.id)
                is JournalEntry.Meal -> carbMeals?.delete(e.meal.id)
                is JournalEntry.Training -> workouts?.delete(e.workout.id)
            }
        }
    }

    fun cancelDelete() {
        _pendingDelete.value = null
    }

    fun confirmDelete() {
        val m = _pendingDelete.value ?: return
        viewModelScope.launch {
            repository.delete(m.id)
            _pendingDelete.value = null
            _editor.value = null
        }
    }

    private fun matches(m: Measurement, q: String, u: GlucoseUnit): Boolean {
        val needle = q.trim()
        if (needle.isEmpty()) return true
        val date = DATE.format(m.measuredAt.atZone(zone()))
        val value = GlucoseFormat.value(m.valueMgDl, u, locale())
        return m.note.orEmpty().contains(needle, ignoreCase = true) ||
            value.startsWith(needle.replace('.', ',')) || value.startsWith(needle.replace(',', '.')) ||
            date.contains(needle)
    }

    private companion object {
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    }

    // ------------------------------------------------ Meal editor: the FPU hint's carb ratio

    /** Latest carb ratio estimate, g/U (from CarbRatioEstimator or null). */
    fun latestCarbRatio(): Double? {
        val st = state.value
        return CoefficientEstimates.carbRatio(st.doses, st.meals, st.cgm, clock.instant(), autoIsf())
    }

    /** Auto ISF (1800/TDD). */
    private fun autoIsf(): Double? = CoefficientEstimates.isf1800(state.value.doses, clock.instant())
}

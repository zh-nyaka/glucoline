package org.universalcgm.features.readings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.ui.GlucoseFormat
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ReadingsUiState(
    val unit: GlucoseUnit = GlucoseUnit.MMOL_L,
    val query: String = "",
    val items: List<Measurement> = emptyList(),
    val totalCount: Int = 0,
    /** CGM (Bluetooth) values as a list (owner request 2026-11-26). */
    val cgm: List<Measurement> = emptyList(),
    /** Insulin injections, newest first. */
    val doses: List<org.universalcgm.core.model.InsulinDose> = emptyList(),
    /** Carb meals, newest first. */
    val meals: List<org.universalcgm.core.model.CarbMeal> = emptyList(),
)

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
) : ViewModel() {
    private val query = MutableStateFlow("")
    private val unit = settings.settings.map { it.unit }

    /** User's ISF for the carb-ratio tab (mg/dL/U); null = auto (1800 rule). */
    private val isf = MutableStateFlow<Double?>(null)
    val customIsf: StateFlow<Double?> = isf
    fun setCustomIsf(mgDl: Double?) {
        isf.value = mgDl
    }

    val state: StateFlow<ReadingsUiState> = combine(
        repository.observeAll(),
        query,
        unit,
        insulinDoses?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()),
        carbMeals?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()),
    ) { all, q, u, doses, meals ->
        ReadingsUiState(
            unit = u, query = q, items = all.filter { matches(it, q, u) }, totalCount = all.size,
            cgm = all.filter { it.sourceType == MeasurementSource.CGM },
            doses = doses.sortedByDescending { it.injectedAt },
            meals = meals.sortedByDescending { it.eatenAt },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReadingsUiState())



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

    // ------------------------------------------------ Bolus calculator data

    /** Latest carb ratio estimate, g/U (from CarbRatioEstimator or null). */
    fun latestCarbRatio(): Double? {
        val now = clock.instant()
        val isfMg = effectiveIsfForCalc() ?: return null
        val r = org.universalcgm.core.model.CarbRatioEstimator.estimate(
            state.value.meals, state.value.doses, state.value.cgm, isfMg, now,
        )
        return r?.medianCarbRatio
    }

    /** Auto ISF (1800/TDD) when no custom value is set. */
    fun autoIsf(): Double? {
        val tdd = org.universalcgm.core.model.CarbRatioEstimator.tdd(state.value.doses, clock.instant())
        return if (tdd > 0) 1800.0 / tdd else null
    }

    private fun effectiveIsfForCalc(): Double? {
        val tdd = org.universalcgm.core.model.CarbRatioEstimator.tdd(state.value.doses, clock.instant())
        return if (tdd > 0) 1800.0 / tdd else null
    }

    /** Latest CGM glucose, mg/dL. */
    fun latestGlucoseMgDl(): Double? =
        state.value.cgm.maxByOrNull { it.measuredAt }?.valueMgDl

    /** Latest CGM trend (mg/dL/min) from the last two points 3-15 min apart. */
    fun latestTrend(): Double? {
        val sorted = state.value.cgm.sortedBy { it.measuredAt }
        if (sorted.size < 2) return null
        val latest = sorted.last()
        val baseline = sorted.dropLast(1).lastOrNull {
            val minutes = java.time.Duration.between(it.measuredAt, latest.measuredAt).toMillis() / 60_000.0
            minutes in 3.0..15.0
        } ?: return null
        val minutes = java.time.Duration.between(baseline.measuredAt, latest.measuredAt).toMillis() / 60_000.0
        return if (minutes >= 3.0) (latest.valueMgDl - baseline.valueMgDl) / minutes else null
    }

    /** Target range from settings (for the calculator's midpoint). */
    fun targetLow(): Double = 70.0
    fun targetHigh(): Double = 180.0
}

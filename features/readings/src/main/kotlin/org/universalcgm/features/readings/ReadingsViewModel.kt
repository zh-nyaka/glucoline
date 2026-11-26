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
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ReadingsUiState(
    val unit: GlucoseUnit = GlucoseUnit.MMOL_L,
    val query: String = "",
    val items: List<Measurement> = emptyList(),
    val totalCount: Int = 0,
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
) : ViewModel() {
    private val query = MutableStateFlow("")
    private val unit = settings.settings.map { it.unit }

    val state: StateFlow<ReadingsUiState> = combine(repository.observeAll(), query, unit) { all, q, u ->
        ReadingsUiState(unit = u, query = q, items = all.filter { matches(it, q, u) }, totalCount = all.size)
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
}

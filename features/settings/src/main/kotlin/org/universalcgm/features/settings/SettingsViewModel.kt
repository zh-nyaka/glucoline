package org.universalcgm.features.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.universalcgm.core.database.CarbMealRepository
import org.universalcgm.core.database.InsulinDoseRepository
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.database.UserSettings
import org.universalcgm.core.database.WorkoutRepository
import org.universalcgm.core.export.CsvDialect
import org.universalcgm.core.export.DocumentSink
import org.universalcgm.core.export.MeasurementCsvExporter
import org.universalcgm.core.export.RecordsCsvExporter
import org.universalcgm.core.model.CarbMeal
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.Workout
import java.io.OutputStreamWriter
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class ExportRange(val from: LocalDate, val to: LocalDate) {
    val isValid: Boolean get() = !from.isAfter(to)

    fun start(zone: ZoneId): Instant = from.atStartOfDay(zone).toInstant()

    /** Inclusive end of the last day. */
    fun end(zone: ZoneId): Instant = to.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1)
}

data class SettingsUiState(
    val settings: UserSettings = UserSettings(),
    val dialect: CsvDialect = CsvDialect.STANDARD,
    val range: ExportRange,
    val rangeCount: Int = 0,
    val totalCount: Int = 0,
    /** Doses + meals + workouts in the range (owner request 2026-12-01). */
    val recordsCount: Int = 0,
)

sealed interface SettingsMessage {
    data class Exported(val count: Int) : SettingsMessage
    data class RecordsExported(val count: Int) : SettingsMessage
    data object ExportFailed : SettingsMessage
    data object PseudonymsRotated : SettingsMessage
    data object AllDeleted : SettingsMessage
}

class SettingsViewModel(
    private val settings: SettingsRepository,
    private val repository: MeasurementRepository,
    private val documents: DocumentSink,
    private val rotatePseudonymSalt: () -> Unit,
    private val clock: Clock,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    /** App locale for the CSV display column (owner request 2026-11-26). */
    private val locale: () -> java.util.Locale = { java.util.Locale.getDefault() },
    /** The diary for the records CSV (owner request 2026-12-01); null = not exported. */
    private val doseRepo: InsulinDoseRepository? = null,
    private val mealRepo: CarbMealRepository? = null,
    private val workoutRepo: WorkoutRepository? = null,
) : ViewModel() {
    private data class Records(val doses: List<InsulinDose>, val meals: List<CarbMeal>, val workouts: List<Workout>) {
        fun inRange(start: Instant, end: Instant) = Records(
            doses.filter { it.injectedAt in start..end },
            meals.filter { it.eatenAt in start..end },
            workouts.filter { it.at in start..end },
        )

        val size: Int get() = doses.size + meals.size + workouts.size
    }

    private val records: Flow<Records> = combine(
        doseRepo?.observeAll() ?: flowOf(emptyList()),
        mealRepo?.observeAll() ?: flowOf(emptyList()),
        workoutRepo?.observeAll() ?: flowOf(emptyList()),
    ) { d, m, w -> Records(d, m, w) }

    private val range = MutableStateFlow(
        clock.instant().atZone(zone()).toLocalDate().let { today -> ExportRange(today.minusDays(29), today) },
    )

    val state: StateFlow<SettingsUiState> = combine(settings.settings, repository.observeAll(), range, records) { s, all, r, rec ->
        SettingsUiState(
            settings = s,
            dialect = dialectOf(s),
            range = r,
            rangeCount = if (r.isValid) exportable(all, r).size else 0,
            totalCount = all.size,
            recordsCount = if (r.isValid) rec.inRange(r.start(zone()), r.end(zone())).size else 0,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState(range = range.value))

    private val _messages = Channel<SettingsMessage>(Channel.BUFFERED)
    val messages: Flow<SettingsMessage> = _messages.receiveAsFlow()

    fun setUnit(unit: GlucoseUnit) = launch { settings.setUnit(unit) }

    fun setDemoMode(enabled: Boolean) = launch { settings.setDemoMode(enabled) }

    /** Target band for Time-in-Range (owner request 2026-11-26). */
    fun setTargetRange(lowMgDl: Double, highMgDl: Double, targetMgDl: Double? = null) = launch {
        settings.setTargetRange(lowMgDl, highMgDl)
        settings.setTarget(targetMgDl)
    }

    /** Glucose chart plot height, dp (owner request 2026-11-28). */
    fun setChartHeight(heightDp: Int) = launch {
        settings.setChartHeight(heightDp)
    }

    /** Glucose chart Y-axis top, mg/dL; null = automatic (owner request 2026-11-30). */
    fun setChartTop(mgDl: Double?) = launch {
        settings.setChartTop(mgDl)
    }

    fun setDialect(dialect: CsvDialect) = launch { settings.setCsvDialect(dialect.name) }

    fun setRange(from: LocalDate = range.value.from, to: LocalDate = range.value.to) {
        range.value = ExportRange(from, to)
    }

    fun suggestedFileName(): String = "universal-cgm-${range.value.from}_${range.value.to}.csv"

    fun suggestedRecordsFileName(): String = "universal-cgm-records-${range.value.from}_${range.value.to}.csv"

    /** Doses, meals and workouts of the range as one CSV ([RecordsCsvExporter]). */
    fun exportRecords(target: String) = launch {
        val r = range.value
        val z = zone()
        val result = runCatching {
            val dialect = dialectOf(settings.settings.first())
            val rows = records.first().inRange(r.start(z), r.end(z))
            documents.write(target) { out ->
                val writer = OutputStreamWriter(out, Charsets.UTF_8)
                RecordsCsvExporter(dialect, z).write(rows.doses, rows.meals, rows.workouts, writer)
                writer.flush()
            }
            rows.size
        }
        _messages.send(result.fold({ SettingsMessage.RecordsExported(it) }, { SettingsMessage.ExportFailed }))
    }

    /** [target] is the SAF document URI the user just created. */
    fun export(target: String) = launch {
        val r = range.value
        val z = zone()
        val result = runCatching {
            val dialect = dialectOf(settings.settings.first())
            val rows = exportable(repository.between(r.start(z), r.end(z)), r)
            documents.write(target) { out ->
                val writer = OutputStreamWriter(out, Charsets.UTF_8)
                MeasurementCsvExporter(dialect, z, locale()).write(rows, writer)
                writer.flush()
            }
            rows.size
        }
        _messages.send(result.fold({ SettingsMessage.Exported(it) }, { SettingsMessage.ExportFailed }))
    }

    fun rotatePseudonyms() {
        rotatePseudonymSalt()
        _messages.trySend(SettingsMessage.PseudonymsRotated)
    }

    fun deleteAll() = launch {
        repository.deleteAll()
        _messages.send(SettingsMessage.AllDeleted)
    }

    private fun exportable(all: List<Measurement>, r: ExportRange): List<Measurement> {
        val z = zone()
        val start = r.start(z)
        val end = r.end(z)
        return all.filter { it.sourceType != MeasurementSource.DEMO && it.measuredAt >= start && it.measuredAt <= end }
    }

    private fun dialectOf(s: UserSettings): CsvDialect =
        s.csvDialect?.let { runCatching { CsvDialect.valueOf(it) }.getOrNull() } ?: CsvDialect.STANDARD

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}

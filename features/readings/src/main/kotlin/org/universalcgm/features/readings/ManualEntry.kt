package org.universalcgm.features.readings

import org.universalcgm.core.model.GlucoseParseResult
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.core.model.parseGlucoseInput
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

enum class ValueError { EMPTY, NOT_A_NUMBER, OUT_OF_RANGE }

enum class TimeError { IN_FUTURE }

enum class NoteError { TOO_LONG }

data class EditorState(
    val existing: Measurement?,
    val valueText: String,
    /** Text the value field was pre-filled with; unchanged text keeps the stored value exactly. */
    val initialValueText: String,
    val date: LocalDate,
    val time: LocalTime,
    val note: String,
    val valueError: ValueError? = null,
    val timeError: TimeError? = null,
    val noteError: NoteError? = null,
) {
    val isEdit: Boolean get() = existing != null
}

object ManualEntryValidator {
    /** Small allowance for clock skew between the meter and the phone. */
    val FUTURE_TOLERANCE: Duration = Duration.ofMinutes(5)

    sealed interface Result {
        data class Valid(val measurement: Measurement) : Result
        data class Invalid(val state: EditorState) : Result
    }

    fun validate(state: EditorState, unit: GlucoseUnit, now: Instant, zone: ZoneId): Result {
        val unchangedValue = state.existing != null && state.valueText == state.initialValueText
        val parsed = if (unchangedValue) GlucoseParseResult.Valid(state.existing!!.valueMgDl) else parseGlucoseInput(state.valueText, unit)
        val valueError = when (parsed) {
            is GlucoseParseResult.Valid -> null
            GlucoseParseResult.Empty -> ValueError.EMPTY
            GlucoseParseResult.NotANumber -> ValueError.NOT_A_NUMBER
            GlucoseParseResult.OutOfRange -> ValueError.OUT_OF_RANGE
        }
        val measuredAt = state.date.atTime(state.time.truncatedTo(ChronoUnit.MINUTES)).atZone(zone).toInstant()
        val timeError = if (measuredAt > now.plus(FUTURE_TOLERANCE)) TimeError.IN_FUTURE else null
        val note = state.note.trim()
        val noteError = if (note.length > Measurement.MAX_NOTE_LENGTH) NoteError.TOO_LONG else null

        if (valueError != null || timeError != null || noteError != null || parsed !is GlucoseParseResult.Valid) {
            return Result.Invalid(state.copy(valueError = valueError, timeError = timeError, noteError = noteError))
        }
        return Result.Valid(
            Measurement(
                id = state.existing?.id ?: UUID.randomUUID(),
                measuredAt = measuredAt,
                measuredAtOffset = zone.rules.getOffset(measuredAt),
                receivedAt = state.existing?.receivedAt ?: now,
                valueMgDl = parsed.mgDl,
                sourceType = MeasurementSource.MANUAL_METER,
                sourceDriverId = Measurement.MANUAL_DRIVER_ID,
                qualityStatus = QualityStatus.UNVERIFIED,
                note = note.ifEmpty { null },
            ),
        )
    }
}

package org.universalcgm.features.readings

import org.universalcgm.core.model.GlucoseConversion
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class ManualEntryValidatorTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private val now = Instant.parse("2026-11-24T09:30:00Z") // 12:30 MSK

    private fun state(value: String, time: LocalTime = LocalTime.of(12, 0), note: String = "", existing: Measurement? = null, initial: String = "") =
        EditorState(existing, value, initial, LocalDate.of(2026, 11, 24), time, note)

    @Test
    fun validEntryProducesManualUnverifiedMeasurement() {
        val r = ManualEntryValidator.validate(state("5,6", note = "  натощак "), GlucoseUnit.MMOL_L, now, zone)
        assertIs<ManualEntryValidator.Result.Valid>(r)
        val m = r.measurement
        assertEquals(Instant.parse("2026-11-24T09:00:00Z"), m.measuredAt)
        assertEquals(ZoneOffset.ofHours(3), m.measuredAtOffset)
        assertEquals(now, m.receivedAt)
        assertEquals(GlucoseConversion.mmolToMgDl(5.6), m.valueMgDl, 1e-9)
        assertEquals(MeasurementSource.MANUAL_METER, m.sourceType)
        assertEquals(QualityStatus.UNVERIFIED, m.qualityStatus)
        assertEquals("натощак", m.note)
        assertNull(m.trend)
    }

    @Test
    fun reportsAllErrorsAtOnce() {
        val r = ManualEntryValidator.validate(state("abc", time = LocalTime.of(13, 0), note = "x".repeat(501)), GlucoseUnit.MMOL_L, now, zone)
        assertIs<ManualEntryValidator.Result.Invalid>(r)
        assertEquals(ValueError.NOT_A_NUMBER, r.state.valueError)
        assertEquals(TimeError.IN_FUTURE, r.state.timeError)
        assertEquals(NoteError.TOO_LONG, r.state.noteError)
    }

    @Test
    fun valueErrors() {
        fun err(v: String, u: GlucoseUnit = GlucoseUnit.MMOL_L) =
            (ManualEntryValidator.validate(state(v), u, now, zone) as ManualEntryValidator.Result.Invalid).state.valueError
        assertEquals(ValueError.EMPTY, err(""))
        assertEquals(ValueError.OUT_OF_RANGE, err("50"))
        assertEquals(ValueError.OUT_OF_RANGE, err("5", GlucoseUnit.MG_DL))
    }

    @Test
    fun smallClockSkewIsTolerated() {
        val r = ManualEntryValidator.validate(state("5.0", time = LocalTime.of(12, 34)), GlucoseUnit.MMOL_L, now, zone)
        assertIs<ManualEntryValidator.Result.Valid>(r)
    }

    @Test
    fun editKeepsIdReceivedAtAndExactValueWhenTextUnchanged() {
        val existing = Measurement(
            id = UUID.randomUUID(),
            measuredAt = Instant.parse("2026-11-24T08:00:00Z"),
            measuredAtOffset = ZoneOffset.ofHours(3),
            receivedAt = Instant.parse("2026-11-24T08:01:00Z"),
            valueMgDl = GlucoseConversion.mmolToMgDl(5.6),
            sourceType = MeasurementSource.MANUAL_METER,
            sourceDriverId = Measurement.MANUAL_DRIVER_ID,
            qualityStatus = QualityStatus.UNVERIFIED,
        )
        // User views in mg/dL ("101") and only edits the note: the stored value must not drift to 101.0.
        val r = ManualEntryValidator.validate(state("101", existing = existing, initial = "101", note = "после еды"), GlucoseUnit.MG_DL, now, zone)
        assertIs<ManualEntryValidator.Result.Valid>(r)
        assertEquals(existing.id, r.measurement.id)
        assertEquals(existing.receivedAt, r.measurement.receivedAt)
        assertEquals(existing.valueMgDl, r.measurement.valueMgDl)
        assertEquals("после еды", r.measurement.note)

        val changed = ManualEntryValidator.validate(state("110", existing = existing, initial = "101"), GlucoseUnit.MG_DL, now, zone)
        assertEquals(110.0, (changed as ManualEntryValidator.Result.Valid).measurement.valueMgDl)
    }
}

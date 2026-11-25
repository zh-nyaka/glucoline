package org.universalcgm.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.core.model.TrendDirection
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Canonical storage: UTC epoch millis + mg/dL. Raw sensor payloads are never stored. */
@Entity(
    tableName = "measurements",
    indices = [Index("measured_at_ms"), Index("source_type")],
)
data class MeasurementEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "measured_at_ms") val measuredAtMs: Long,
    @ColumnInfo(name = "measured_at_offset_s") val measuredAtOffsetSeconds: Int?,
    @ColumnInfo(name = "received_at_ms") val receivedAtMs: Long,
    @ColumnInfo(name = "value_mg_dl") val valueMgDl: Double,
    @ColumnInfo(name = "source_type") val sourceType: String,
    @ColumnInfo(name = "source_driver_id") val sourceDriverId: String,
    @ColumnInfo(name = "session_ref") val sessionRef: String?,
    @ColumnInfo(name = "quality_status") val qualityStatus: String,
    @ColumnInfo(name = "trend") val trend: String?,
    @ColumnInfo(name = "note") val note: String?,
)

internal fun Measurement.toEntity() = MeasurementEntity(
    id = id.toString(),
    measuredAtMs = measuredAt.toEpochMilli(),
    measuredAtOffsetSeconds = measuredAtOffset?.totalSeconds,
    receivedAtMs = receivedAt.toEpochMilli(),
    valueMgDl = valueMgDl,
    sourceType = sourceType.name,
    sourceDriverId = sourceDriverId,
    sessionRef = sessionRef,
    qualityStatus = qualityStatus.name,
    trend = trend?.name,
    note = note,
)

internal fun MeasurementEntity.toModel() = Measurement(
    id = UUID.fromString(id),
    measuredAt = Instant.ofEpochMilli(measuredAtMs),
    measuredAtOffset = measuredAtOffsetSeconds?.let { ZoneOffset.ofTotalSeconds(it) },
    receivedAt = Instant.ofEpochMilli(receivedAtMs),
    valueMgDl = valueMgDl,
    sourceType = MeasurementSource.valueOf(sourceType),
    sourceDriverId = sourceDriverId,
    sessionRef = sessionRef,
    qualityStatus = QualityStatus.valueOf(qualityStatus),
    trend = trend?.let { TrendDirection.valueOf(it) },
    note = note,
)

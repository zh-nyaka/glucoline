package org.universalcgm.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.universalcgm.core.model.HealthEntry
import java.time.Instant
import java.util.UUID

/** Health ratings: metric id + timestamp + 1-10 score (owner feature 2026-11-27). */
@Entity(
    tableName = "health_entries",
    indices = [Index("metric_id")],
)
data class HealthEntryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "metric_id") val metricId: String,
    @ColumnInfo(name = "at_ms") val atMs: Long,
    @ColumnInfo(name = "score") val score: Int,
    @ColumnInfo(name = "numeric_value") val numericValue: Double? = null,
    @ColumnInfo(name = "unit") val unit: String? = null,
)

internal fun HealthEntry.toEntity() = HealthEntryEntity(
    id = id.toString(),
    metricId = metricId,
    atMs = at.toEpochMilli(),
    score = score,
    numericValue = numericValue,
    unit = unit,
)

internal fun HealthEntryEntity.toModel() = HealthEntry(
    id = UUID.fromString(id),
    metricId = metricId,
    at = Instant.ofEpochMilli(atMs),
    score = score,
    numericValue = numericValue,
    unit = unit,
)

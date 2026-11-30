package org.universalcgm.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.universalcgm.core.model.KetoneMeasurement
import java.time.Instant
import java.util.UUID

/** Blood-ketone measurements in mmol/L (owner request 2026-11-28). */
@Entity(
    tableName = "ketone_entries",
    indices = [Index("at_ms")],
)
data class KetoneEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "at_ms") val atMs: Long,
    @ColumnInfo(name = "value_mmol") val valueMmol: Double,
)

internal fun KetoneMeasurement.toEntity() = KetoneEntity(
    id = id.toString(),
    atMs = at.toEpochMilli(),
    valueMmol = valueMmolL,
)

internal fun KetoneEntity.toModel() = KetoneMeasurement(
    id = UUID.fromString(id),
    at = Instant.ofEpochMilli(atMs),
    valueMmolL = valueMmol,
)

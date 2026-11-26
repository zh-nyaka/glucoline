package org.universalcgm.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.universalcgm.core.model.InsulinDose
import org.universalcgm.core.model.InsulinProfile
import java.time.Instant
import java.util.UUID

/** Insulin injections: UTC epoch millis + profile id + units (owner feature 2026-11-26). */
@Entity(
    tableName = "insulin_doses",
    indices = [Index("injected_at_ms")],
)
data class InsulinDoseEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "injected_at_ms") val injectedAtMs: Long,
    @ColumnInfo(name = "profile_id") val profileId: String,
    @ColumnInfo(name = "units") val units: Double,
)

internal fun InsulinDose.toEntity() = InsulinDoseEntity(
    id = id.toString(),
    injectedAtMs = injectedAt.toEpochMilli(),
    profileId = profileId,
    units = units,
)

internal fun InsulinDoseEntity.toModel() = InsulinDose(
    id = UUID.fromString(id),
    injectedAt = Instant.ofEpochMilli(injectedAtMs),
    profileId = profileId,
    units = units,
)

package org.universalcgm.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import org.universalcgm.core.model.Workout
import org.universalcgm.core.model.WorkoutType
import java.time.Instant
import java.util.UUID

/** Workouts: type + start + duration (owner request 2026-11-28: bands on the chart). */
@Entity(
    tableName = "workouts",
    indices = [Index("at_ms")],
)
data class WorkoutEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "at_ms") val atMs: Long,
    @ColumnInfo(name = "workout_type") val workoutType: String,
    @ColumnInfo(name = "duration_minutes") val durationMinutes: Int,
)

internal fun Workout.toEntity() = WorkoutEntity(
    id = id.toString(),
    atMs = at.toEpochMilli(),
    workoutType = type.name,
    durationMinutes = durationMinutes,
)

internal fun WorkoutEntity.toModel() = Workout(
    type = WorkoutType.entries.firstOrNull { it.name == workoutType } ?: WorkoutType.CARDIO,
    at = Instant.ofEpochMilli(atMs),
    durationMinutes = durationMinutes,
    id = UUID.fromString(id),
)

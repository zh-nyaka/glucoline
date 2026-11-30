package org.universalcgm.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkoutDao {
    @Query("SELECT * FROM workouts ORDER BY at_ms")
    fun observeAll(): Flow<List<WorkoutEntity>>

    @Upsert
    suspend fun upsert(entity: WorkoutEntity)

    @Query("DELETE FROM workouts WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM workouts")
    suspend fun deleteAll()
}

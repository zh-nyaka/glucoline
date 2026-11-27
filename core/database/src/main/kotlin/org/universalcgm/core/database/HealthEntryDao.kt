package org.universalcgm.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface HealthEntryDao {
    @Query("SELECT * FROM health_entries ORDER BY at_ms DESC")
    fun observeAll(): Flow<List<HealthEntryEntity>>

    @Query("SELECT * FROM health_entries WHERE metric_id = :metricId ORDER BY at_ms DESC")
    fun observeForMetric(metricId: String): Flow<List<HealthEntryEntity>>

    @Upsert
    suspend fun upsert(entity: HealthEntryEntity)

    @Query("DELETE FROM health_entries WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM health_entries WHERE metric_id = :metricId")
    suspend fun deleteForMetric(metricId: String)
}

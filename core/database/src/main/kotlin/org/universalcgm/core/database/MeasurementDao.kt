package org.universalcgm.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface MeasurementDao {
    @Query("SELECT * FROM measurements ORDER BY measured_at_ms DESC")
    fun observeAll(): Flow<List<MeasurementEntity>>

    @Query("SELECT * FROM measurements WHERE measured_at_ms >= :fromMs ORDER BY measured_at_ms")
    fun observeSince(fromMs: Long): Flow<List<MeasurementEntity>>

    @Query("SELECT * FROM measurements WHERE measured_at_ms BETWEEN :fromMs AND :toMs ORDER BY measured_at_ms")
    suspend fun between(fromMs: Long, toMs: Long): List<MeasurementEntity>

    @Query("SELECT * FROM measurements WHERE id = :id")
    suspend fun get(id: String): MeasurementEntity?

    @Upsert
    suspend fun upsert(entity: MeasurementEntity)

    @Query("DELETE FROM measurements WHERE id = :id")
    suspend fun delete(id: String): Int

    @Query("DELETE FROM measurements")
    suspend fun deleteAll()
}

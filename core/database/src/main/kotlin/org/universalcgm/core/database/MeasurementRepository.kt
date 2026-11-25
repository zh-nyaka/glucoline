package org.universalcgm.core.database

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import java.time.Instant
import java.util.UUID

interface MeasurementRepository {
    fun observeAll(): Flow<List<Measurement>>
    fun observeSince(from: Instant): Flow<List<Measurement>>
    suspend fun get(id: UUID): Measurement?
    suspend fun between(from: Instant, to: Instant): List<Measurement>
    suspend fun save(measurement: Measurement)
    suspend fun delete(id: UUID): Boolean
    suspend fun deleteAll()
}

class RoomMeasurementRepository(private val dao: MeasurementDao) : MeasurementRepository {
    override fun observeAll(): Flow<List<Measurement>> = dao.observeAll().map { list -> list.map { it.toModel() } }

    override fun observeSince(from: Instant): Flow<List<Measurement>> =
        dao.observeSince(from.toEpochMilli()).map { list -> list.map { it.toModel() } }

    override suspend fun get(id: UUID): Measurement? = dao.get(id.toString())?.toModel()

    override suspend fun between(from: Instant, to: Instant): List<Measurement> =
        dao.between(from.toEpochMilli(), to.toEpochMilli()).map { it.toModel() }

    /** Demo data is synthetic and lives only in memory; refusing it here keeps it out of storage and exports. */
    override suspend fun save(measurement: Measurement) {
        require(measurement.sourceType != MeasurementSource.DEMO) { "demo data is never persisted" }
        dao.upsert(measurement.toEntity())
    }

    override suspend fun delete(id: UUID): Boolean = dao.delete(id.toString()) > 0

    override suspend fun deleteAll() = dao.deleteAll()
}

/** Entry point for the app module, so Room stays an implementation detail of this module. */
fun createMeasurementRepository(context: android.content.Context): MeasurementRepository =
    RoomMeasurementRepository(AppDatabase.create(context).measurements())

package org.universalcgm.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeasurementRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: RoomMeasurementRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = RoomMeasurementRepository(db.measurements())
    }

    @After
    fun tearDown() = db.close()

    private fun manual(at: String, mgDl: Double = 100.9, note: String? = null) = Measurement(
        id = UUID.randomUUID(),
        measuredAt = Instant.parse(at),
        measuredAtOffset = ZoneOffset.ofHours(3),
        receivedAt = Instant.parse("2026-11-24T12:00:00Z"),
        valueMgDl = mgDl,
        sourceType = MeasurementSource.MANUAL_METER,
        sourceDriverId = Measurement.MANUAL_DRIVER_ID,
        qualityStatus = QualityStatus.UNVERIFIED,
        note = note,
    )

    @Test
    fun roundTripsEveryField() = runTest {
        val m = manual("2026-11-24T09:30:00Z", 100.90192, "натощак")
        repo.save(m)
        assertEquals(m, repo.get(m.id))
    }

    @Test
    fun observeAllIsNewestFirstAndSinceIsOldestFirst() = runTest {
        val a = manual("2026-11-24T08:00:00Z")
        val b = manual("2026-11-24T10:00:00Z")
        val c = manual("2026-11-20T10:00:00Z")
        listOf(a, b, c).forEach { repo.save(it) }
        assertContentEquals(listOf(b, a, c), repo.observeAll().first())
        assertContentEquals(listOf(a, b), repo.observeSince(Instant.parse("2026-11-24T00:00:00Z")).first())
        assertContentEquals(listOf(c, a), repo.between(Instant.parse("2026-11-20T00:00:00Z"), Instant.parse("2026-11-24T09:00:00Z")))
    }

    @Test
    fun editAndDelete() = runTest {
        val m = manual("2026-11-24T09:30:00Z")
        repo.save(m)
        repo.save(m.copy(valueMgDl = 120.0, note = "исправлено"))
        assertEquals(120.0, repo.get(m.id)!!.valueMgDl)
        assertEquals(1, repo.observeAll().first().size)
        assertTrue(repo.delete(m.id))
        assertFalse(repo.delete(m.id))
        assertNull(repo.get(m.id))
    }

    @Test
    fun deleteAllClearsEverything() = runTest {
        repo.save(manual("2026-11-24T09:30:00Z"))
        repo.save(manual("2026-11-24T10:30:00Z"))
        repo.deleteAll()
        assertTrue(repo.observeAll().first().isEmpty())
    }

    @Test
    fun refusesToPersistDemoData() = runTest {
        val demo = manual("2026-11-24T09:30:00Z").copy(sourceType = MeasurementSource.DEMO, note = null)
        assertFailsWith<IllegalArgumentException> { repo.save(demo) }
    }
}

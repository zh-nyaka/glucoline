package org.universalcgm.core.database

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** File-backed database survives close/reopen (i.e. an app restart). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PersistenceAcrossRestartTest {
    @Test
    fun valuesSurviveReopen() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val m = Measurement(
            id = UUID.randomUUID(),
            measuredAt = Instant.parse("2026-11-24T09:30:00Z"),
            measuredAtOffset = null,
            receivedAt = Instant.parse("2026-11-24T09:30:10Z"),
            valueMgDl = 99.0,
            sourceType = MeasurementSource.MANUAL_METER,
            sourceDriverId = Measurement.MANUAL_DRIVER_ID,
            qualityStatus = QualityStatus.UNVERIFIED,
        )
        AppDatabase.create(context).let { db ->
            RoomMeasurementRepository(db.measurements()).save(m)
            db.close()
        }
        AppDatabase.create(context).let { db ->
            assertContentEquals(listOf(m), RoomMeasurementRepository(db.measurements()).observeAll().first())
            db.close()
        }
    }

    @Test
    fun settingsDefaultsAndUpdates() = runTest {
        val repo = DataStoreSettingsRepository(ApplicationProvider.getApplicationContext())
        val initial = repo.settings.first()
        assertEquals(GlucoseUnit.MMOL_L, initial.unit)
        assertFalse(initial.demoMode)
        assertFalse(initial.disclaimerAccepted)
        repo.setUnit(GlucoseUnit.MG_DL)
        repo.setDemoMode(true)
        repo.acceptDisclaimer()
        val updated = repo.settings.first()
        assertEquals(UserSettings(GlucoseUnit.MG_DL, demoMode = true, disclaimerAccepted = true), updated)
    }

    @Test
    fun saltIsStableUntilRotated() {
        val store = InstallSaltStore(ApplicationProvider.getApplicationContext())
        val a = store.salt()
        assertContentEquals(a, InstallSaltStore(ApplicationProvider.getApplicationContext()).salt())
        store.rotate()
        assertFalse(a.contentEquals(store.salt()))
    }
}

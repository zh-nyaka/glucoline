package org.universalcgm.features.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.database.UserSettings
import org.universalcgm.core.export.CsvDialect
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val MSK = ZoneId.of("Europe/Moscow")

private class Repo(list: List<Measurement>) : MeasurementRepository {
    val data = MutableStateFlow(list)
    override fun observeAll(): Flow<List<Measurement>> = data
    override fun observeSince(from: Instant): Flow<List<Measurement>> = data
    override suspend fun get(id: UUID) = null
    override suspend fun between(from: Instant, to: Instant) = data.value.filter { it.measuredAt in from..to }
    override suspend fun save(measurement: Measurement) = Unit
    override suspend fun delete(id: UUID) = false
    override suspend fun deleteAll() {
        data.value = emptyList()
    }
}

private class Settings : SettingsRepository {
    val state = MutableStateFlow(UserSettings())
    override val settings: Flow<UserSettings> = state
    override suspend fun setUnit(unit: GlucoseUnit) { state.value = state.value.copy(unit = unit) }
    override suspend fun setDemoMode(enabled: Boolean) { state.value = state.value.copy(demoMode = enabled) }
    override suspend fun acceptDisclaimer() = Unit
    override suspend fun setCsvDialect(name: String) { state.value = state.value.copy(csvDialect = name) }
    override suspend fun setTargetRange(lowMgDl: Double, highMgDl: Double) = Unit
    override suspend fun setChartHeight(heightDp: Int) { state.value = state.value.copy(chartHeightDp = heightDp) }
    override suspend fun setChartTop(mgDl: Double?) { state.value = state.value.copy(chartTopMgDl = mgDl) }
}

private fun manual(at: String) = Measurement(
    id = UUID.randomUUID(),
    measuredAt = Instant.parse(at),
    measuredAtOffset = ZoneOffset.ofHours(3),
    receivedAt = Instant.parse(at),
    valueMgDl = 100.0,
    sourceType = MeasurementSource.MANUAL_METER,
    sourceDriverId = Measurement.MANUAL_DRIVER_ID,
    qualityStatus = QualityStatus.UNVERIFIED,
)

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val clock = Clock.fixed(Instant.parse("2026-11-24T09:00:00Z"), ZoneOffset.UTC)
    private val written = ByteArrayOutputStream()
    private var rotated = 0

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm(repo: Repo, settings: Settings = Settings()) = SettingsViewModel(
        settings = settings,
        repository = repo,
        documents = { _, content -> content(written) },
        rotatePseudonymSalt = { rotated++ },
        clock = clock,
        zone = { MSK },
    )

    @Test
    fun defaultRangeIsLast30DaysInLocalZone() = runTest {
        val v = vm(Repo(emptyList()))
        assertEquals(ExportRange(LocalDate.of(2026, 10, 26), LocalDate.of(2026, 11, 24)), v.state.value.range)
        assertEquals("universal-cgm-2026-10-26_2026-11-24.csv", v.suggestedFileName())
    }

    @Test
    fun exportWritesOnlyRowsInsideLocalDayBoundaries() = runTest {
        // 2026-11-23T21:30Z is 00:30 on Nov 24 in Moscow; 2026-11-23T20:30Z is 23:30 on Nov 23.
        val inside = manual("2026-11-23T21:30:00Z")
        val outside = manual("2026-11-23T20:30:00Z")
        val v = vm(Repo(listOf(inside, outside)))
        v.setRange(from = LocalDate.of(2026, 11, 24), to = LocalDate.of(2026, 11, 24))
        val state = v.state.first { it.range.from == LocalDate.of(2026, 11, 24) }
        assertEquals(1, state.rangeCount)
        v.export("content://x")
        assertEquals(SettingsMessage.Exported(1), v.messages.first())
        val csv = written.toString(Charsets.UTF_8)
        assertTrue(csv.contains(inside.id.toString()))
        assertFalse(csv.contains(outside.id.toString()))
        assertTrue(csv.contains("2026-11-24T00:30:00+03:00"))
    }

    @Test
    fun dialectSettingIsUsedForExport() = runTest {
        val settings = Settings()
        val v = vm(Repo(listOf(manual("2026-11-24T08:00:00Z"))), settings)
        v.setDialect(CsvDialect.EXCEL_RU)
        v.state.first { it.dialect == CsvDialect.EXCEL_RU }
        v.export("content://x")
        v.messages.first()
        assertTrue(written.toString(Charsets.UTF_8).contains("schema_version;id;"))
    }

    @Test
    fun invalidRangeHasNoExportableRows() = runTest {
        val v = vm(Repo(listOf(manual("2026-11-24T08:00:00Z"))))
        v.setRange(from = LocalDate.of(2026, 11, 25), to = LocalDate.of(2026, 11, 24))
        val s = v.state.first { !it.range.isValid }
        assertEquals(0, s.rangeCount)
    }

    @Test
    fun shareAllHandsGlucoseCsvToShareSheet() = runTest {
        val shared = mutableListOf<Pair<String, String>>()
        val v = SettingsViewModel(
            settings = Settings(),
            repository = Repo(listOf(manual("2026-11-24T08:00:00Z"))),
            documents = { _, _ -> error("not used") },
            rotatePseudonymSalt = {},
            clock = clock,
            zone = { MSK },
            sharer = { files ->
                files.forEach { f -> shared += f.name to ByteArrayOutputStream().also(f.content).toString(Charsets.UTF_8) }
            },
        )
        v.shareAll()
        assertEquals(SettingsMessage.Shared(1, 0), v.messages.first())
        // No diary rows → only the glucose file.
        assertEquals(listOf("universal-cgm-2026-10-26_2026-11-24.csv"), shared.map { it.first })
        assertTrue(shared.single().second.contains("schema_version,id,"))
    }

    @Test
    fun failedWriteIsReported() = runTest {
        val v = SettingsViewModel(Settings(), Repo(emptyList()), { _, _ -> error("disk full") }, {}, clock, { MSK })
        v.export("content://x")
        assertEquals(SettingsMessage.ExportFailed, v.messages.first())
    }

    @Test
    fun privacyActions() = runTest {
        val repo = Repo(listOf(manual("2026-11-24T08:00:00Z")))
        val v = vm(repo)
        v.rotatePseudonyms()
        assertEquals(1, rotated)
        assertEquals(SettingsMessage.PseudonymsRotated, v.messages.first())
        v.deleteAll()
        assertEquals(SettingsMessage.AllDeleted, v.messages.first())
        assertTrue(repo.data.value.isEmpty())
    }
}

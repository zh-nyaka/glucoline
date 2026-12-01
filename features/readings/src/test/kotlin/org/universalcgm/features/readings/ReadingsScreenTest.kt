package org.universalcgm.features.readings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.database.UserSettings
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.ui.UniversalCgmTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal class FakeMeasurementRepository : MeasurementRepository {
    val data = MutableStateFlow<List<Measurement>>(emptyList())
    override fun observeAll(): Flow<List<Measurement>> = data.map { l -> l.sortedByDescending { it.measuredAt } }
    override fun observeSince(from: Instant): Flow<List<Measurement>> = data.map { l -> l.filter { it.measuredAt >= from } }
    override suspend fun get(id: UUID) = data.value.firstOrNull { it.id == id }
    override suspend fun between(from: Instant, to: Instant) = data.value.filter { it.measuredAt in from..to }
    override suspend fun save(measurement: Measurement) {
        require(measurement.sourceType != MeasurementSource.DEMO)
        data.value = data.value.filterNot { it.id == measurement.id } + measurement
    }
    override suspend fun delete(id: UUID): Boolean = (get(id) != null).also { data.value = data.value.filterNot { it.id == id } }
    override suspend fun deleteAll() {
        data.value = emptyList()
    }
}

internal class FakeSettings(unit: GlucoseUnit = GlucoseUnit.MMOL_L) : SettingsRepository {
    val state = MutableStateFlow(UserSettings(unit = unit, disclaimerAccepted = true))
    override val settings: Flow<UserSettings> = state
    override suspend fun setUnit(unit: GlucoseUnit) { state.value = state.value.copy(unit = unit) }
    override suspend fun setDemoMode(enabled: Boolean) { state.value = state.value.copy(demoMode = enabled) }
    override suspend fun acceptDisclaimer() { state.value = state.value.copy(disclaimerAccepted = true) }
    override suspend fun setCsvDialect(name: String) { state.value = state.value.copy(csvDialect = name) }
    override suspend fun setTargetRange(lowMgDl: Double, highMgDl: Double) = Unit
    override suspend fun setChartHeight(heightDp: Int) { state.value = state.value.copy(chartHeightDp = heightDp) }
    override suspend fun setChartTop(mgDl: Double?) { state.value = state.value.copy(chartTopMgDl = mgDl) }
}

/** Compose UI test running on the JVM via Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru")
class ReadingsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val repo = FakeMeasurementRepository()
    private val clock = Clock.fixed(Instant.parse("2026-11-24T09:30:00Z"), ZoneId.of("UTC"))

    private fun setUp(): ReadingsViewModel {
        Locale.setDefault(Locale.forLanguageTag("ru-RU"))
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Moscow"))
        val vm = ReadingsViewModel(repo, FakeSettings(), clock, { ZoneId.of("Europe/Moscow") }, { Locale.forLanguageTag("ru-RU") })
        compose.setContent { UniversalCgmTheme { ReadingsScreen(vm) } }
        return vm
    }

    @Test
    fun outOfRangeValueShowsErrorAndIsNotSaved() {
        setUp()
        compose.onNodeWithContentDescription("Добавить").performClick()
        compose.onNodeWithText("Глюкометр").performClick() // «Все» asks which kind
        compose.onNodeWithTag("value_field").performTextInput("56")
        compose.onNodeWithText("Сохранить").performClick()
        compose.onNodeWithText("Значение вне допустимого диапазона").assertIsDisplayed()
        assertEquals(0, repo.data.value.size)
    }

    @Test
    fun validValueIsSavedAndListed() {
        setUp()
        compose.onNodeWithContentDescription("Добавить").performClick()
        compose.onNodeWithText("Глюкометр").performClick() // «Все» asks which kind
        compose.onNodeWithTag("value_field").performTextInput("5,6")
        compose.onNodeWithText("Сохранить").performClick()
        compose.waitForIdle()
        assertEquals(1, repo.data.value.size)
        assertEquals(MeasurementSource.MANUAL_METER, repo.data.value.single().sourceType)
        // Row exposes one accessible label: value, unit, time, source.
        compose.onNodeWithContentDescription("5,6 ммоль/л, 12:30, Глюкометр").assertIsDisplayed()
    }

    @Test
    fun allFeedLeavesCgmOutAndMixesKinds() {
        val now = java.time.Instant.parse("2026-11-30T09:00:00Z")
        fun m(min: Long, src: MeasurementSource) = Measurement(
            id = UUID.randomUUID(), measuredAt = now.minusSeconds(min * 60), measuredAtOffset = null,
            receivedAt = now, valueMgDl = 120.0, sourceType = src, sourceDriverId = "test",
            qualityStatus = org.universalcgm.core.model.QualityStatus.VERIFIED,
        )
        val state = ReadingsUiState(
            items = listOf(m(1, MeasurementSource.CGM), m(5, MeasurementSource.MANUAL_METER)),
            manual = listOf(m(5, MeasurementSource.MANUAL_METER)),
            doses = listOf(org.universalcgm.core.model.InsulinDose(java.util.UUID.randomUUID(), now, "aspart", 4.0)),
        )
        val all = Journal.entries(state, JournalFilter.ALL)
        assertEquals(2, all.size)
        assertTrue(all.first() is JournalEntry.Insulin) // newest first
        assertEquals(2, Journal.entries(state, JournalFilter.GLUCOSE).size) // CGM lives here
    }

    @Test
    fun deleteDayRemovesOnlyThatDaysRows() {
        fun meter(at: String) = Measurement(
            id = UUID.randomUUID(), measuredAt = Instant.parse(at), measuredAtOffset = null,
            receivedAt = Instant.parse(at), valueMgDl = 110.0, sourceType = MeasurementSource.MANUAL_METER,
            sourceDriverId = Measurement.MANUAL_DRIVER_ID, qualityStatus = org.universalcgm.core.model.QualityStatus.UNVERIFIED,
        )
        val today = meter("2026-11-24T08:00:00Z")
        val yesterday1 = meter("2026-11-23T08:00:00Z")
        val yesterday2 = meter("2026-11-23T15:00:00Z")
        repo.data.value = listOf(today, yesterday1, yesterday2)
        setUp()
        // Newest day first: the second trash icon is 23 November's.
        compose.onAllNodesWithContentDescription("Удалить записи за", substring = true)[1].performClick()
        compose.onNodeWithText("глюкоза: 2", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Удалить").performClick()
        compose.waitForIdle()
        assertEquals(listOf(today.id), repo.data.value.map { it.id })
    }
}

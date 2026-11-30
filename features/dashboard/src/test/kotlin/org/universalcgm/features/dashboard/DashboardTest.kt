package org.universalcgm.features.dashboard

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.universalcgm.core.charts.TimeWindow
import org.universalcgm.core.database.MeasurementRepository
import org.universalcgm.core.database.SettingsRepository
import org.universalcgm.core.database.UserSettings
import org.universalcgm.core.model.GlucoseUnit
import org.universalcgm.core.model.Measurement
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.QualityStatus
import org.universalcgm.core.ui.UniversalCgmTheme
import org.universalcgm.drivers.demo.DemoGlucoseGenerator
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val NOW = Instant.parse("2026-11-24T12:00:00Z")

private class Repo(list: List<Measurement>) : MeasurementRepository {
    val data = MutableStateFlow(list)
    override fun observeAll(): Flow<List<Measurement>> = data
    override fun observeSince(from: Instant): Flow<List<Measurement>> = data
    override suspend fun get(id: UUID) = null
    override suspend fun between(from: Instant, to: Instant) = data.value
    override suspend fun save(measurement: Measurement) = Unit
    override suspend fun delete(id: UUID) = false
    override suspend fun deleteAll() = Unit
}

private class Settings(demo: Boolean) : SettingsRepository {
    val state = MutableStateFlow(UserSettings(demoMode = demo, disclaimerAccepted = true))
    override val settings: Flow<UserSettings> = state
    override suspend fun setUnit(unit: GlucoseUnit) = Unit
    override suspend fun setDemoMode(enabled: Boolean) { state.value = state.value.copy(demoMode = enabled) }
    override suspend fun acceptDisclaimer() = Unit
    override suspend fun setCsvDialect(name: String) = Unit
    override suspend fun setTargetRange(lowMgDl: Double, highMgDl: Double) = Unit
    override suspend fun setChartHeight(heightDp: Int) = Unit
    override suspend fun setChartTop(mgDl: Double?) = Unit
}

private fun manual(hoursAgo: Long, mgDl: Double) = Measurement(
    id = UUID.randomUUID(),
    measuredAt = NOW.minus(Duration.ofHours(hoursAgo)),
    measuredAtOffset = ZoneOffset.UTC,
    receivedAt = NOW,
    valueMgDl = mgDl,
    sourceType = MeasurementSource.MANUAL_METER,
    sourceDriverId = Measurement.MANUAL_DRIVER_ID,
    qualityStatus = QualityStatus.UNVERIFIED,
)

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru")
class DashboardTest {
    @get:Rule
    val compose = createComposeRule()

    private val clock = Clock.fixed(NOW, ZoneOffset.UTC)

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm(data: List<Measurement>, demo: Boolean) =
        DashboardViewModel(Repo(data), Settings(demo), DemoGlucoseGenerator(), clock)

    private fun DashboardViewModel.awaitState(predicate: (DashboardUiState) -> Boolean = { true }) = runBlocking {
        withTimeout(5_000) { state.filterNotNull().first(predicate) }
    }

    @Test
    fun withoutDemoModeOnlyManualDataIsCharted() {
        val v = vm(listOf(manual(2, 100.0), manual(30, 120.0)), demo = false)
        val s = v.awaitState()
        assertNull(s.chart.series(MeasurementSource.DEMO))
        assertEquals(1, s.chart.series(MeasurementSource.MANUAL_METER)!!.pointCount)
        assertEquals(NOW.minus(Duration.ofHours(2)), s.latestManual!!.measuredAt)
        assertNull(s.chart.series(MeasurementSource.CGM)?.takeIf { it.pointCount > 0 })
    }

    @Test
    fun demoModeAddsLabelledSyntheticSeriesThatCanBeHidden() {
        val v = vm(emptyList(), demo = true)
        val s = v.awaitState()
        assertTrue(s.chart.series(MeasurementSource.DEMO)!!.pointCount > 200)
        assertNull(s.latestManual) // demo data never counts as a "latest reading"
        v.toggleSource(MeasurementSource.DEMO)
        assertNull(v.awaitState { MeasurementSource.DEMO !in it.selectedSources }.chart.series(MeasurementSource.DEMO))
    }

    @Test
    fun cgmCannotBeSelectedAndWindowSwitches() {
        val v = vm(emptyList(), demo = false)
        v.awaitState()
        v.toggleSource(MeasurementSource.CGM)
        v.selectWindow(TimeWindow.D7)
        val s = v.awaitState { it.window == TimeWindow.D7 }
        assertTrue(MeasurementSource.CGM !in s.selectedSources)
    }

    @Test
    fun screenShowsValueCardAndWindowSelectorWithoutExplanations() {
        val v = vm(listOf(manual(2, 100.90192)), demo = true)
        v.awaitState()
        compose.setContent { UniversalCgmTheme { DashboardScreen(v) } }
        // Owner redesign 2026-11-26: only the value with its time, the chart with the
        // window selector, TIR/sensor cards — no banner, no legends, no quality remarks.
        compose.onNodeWithText("Включён демо-режим").assertIsDisplayed()
        compose.onNodeWithContentDescription("Последнее измерение: 5,6 ммоль/л", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("24 ч").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("3 мес").performScrollTo().assertExists()
        compose.onNodeWithContentDescription("ДЕМО — синтетические данные, не измерения — точек", substring = true).assertExists()
    }
}

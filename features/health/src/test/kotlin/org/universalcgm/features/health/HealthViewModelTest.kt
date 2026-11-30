package org.universalcgm.features.health

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.universalcgm.core.database.HealthEntryRepository
import org.universalcgm.core.model.HealthEntry
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pins the BMI inputs' persistence (owner request 2026-11-30: «в показателях здоровья
 * введенные данные запоминать»): saving height & weight stores BOTH as entries — height
 * as the hidden support metric, weight as the catalog's «Вес» metric, so the metric
 * card, the dynamics and the re-check hint pick them up too.
 */
class HealthViewModelTest {
    private class FakeRepo : HealthEntryRepository {
        val stored = MutableStateFlow<List<HealthEntry>>(emptyList())
        override fun observeAll() = stored
        override suspend fun save(entry: HealthEntry) { stored.value = stored.value + entry }
        override suspend fun delete(id: UUID): Boolean = true
        override suspend fun deleteForMetric(metricId: String) {}
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `saving height and weight persists both entries`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val repo = FakeRepo()
        val clock = Clock.fixed(Instant.parse("2026-11-30T12:00:00Z"), ZoneOffset.UTC)
        val vm = HealthViewModel(repo, clock)

        vm.saveHeightWeight(175.0, 79.5)
        advanceUntilIdle()

        val saved = repo.stored.value
        assertEquals(2, saved.size)
        val height = saved.first { it.metricId == "height" }
        assertEquals(175.0, height.numericValue)
        assertEquals("см", height.unit)
        val weight = saved.first { it.metricId == "weight" }
        assertEquals(79.5, weight.numericValue)
        assertEquals("кг", weight.unit)
        // Both at the app clock's moment.
        assertEquals(clock.instant(), height.at)
        assertEquals(clock.instant(), weight.at)
        // And the observed flow the tab collects sees them too — the tab subscribes
        // (that is what makes WhileSubscribed flow the saved data), so subscribe here.
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.entries.collect {} }
        advanceUntilIdle()
        assertEquals(2, vm.entries.value.size)
        assertNotNull(vm.entries.value.first { it.metricId == "weight" })
    }

    @Test
    fun `a second save grows the history for the dynamics`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val repo = FakeRepo()
        var t = Instant.parse("2026-11-01T12:00:00Z")
        val clock = object : Clock() {
            override fun getZone(): ZoneOffset = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId) = this
            override fun instant(): Instant = t
        }
        val vm = HealthViewModel(repo, clock)
        vm.saveHeightWeight(175.0, 81.2)
        advanceUntilIdle()
        t = Instant.parse("2026-11-30T12:00:00Z")
        vm.saveHeightWeight(175.0, 79.1)
        advanceUntilIdle()

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.entries.collect {} }
        advanceUntilIdle()
        val weights = vm.entries.value.filter { it.metricId == "weight" }
        assertEquals(2, weights.size)
        assertTrue(weights.first().at > weights.last().at)
    }
}

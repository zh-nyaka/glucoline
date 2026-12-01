package org.universalcgm.features.health

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollAction
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.universalcgm.core.database.HealthEntryRepository
import org.universalcgm.core.model.HealthEntry
import org.universalcgm.core.ui.UniversalCgmTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

/** Owner request 2026-12-01: metrics are ADDED as many times as needed and keep their dynamics. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru")
class HealthMetricsTabTest {
    @get:Rule
    val compose = createComposeRule()

    private class Repo : HealthEntryRepository {
        val stored = MutableStateFlow<List<HealthEntry>>(emptyList())
        override fun observeAll() = stored
        override suspend fun save(entry: HealthEntry) { stored.value = stored.value + entry }
        override suspend fun delete(id: UUID): Boolean = stored.value.any { it.id == id }.also { stored.value = stored.value.filterNot { e -> e.id == id } }
        override suspend fun deleteForMetric(metricId: String) {}
    }

    @Test
    fun ratingsAccumulateWithDynamics() {
        val repo = Repo()
        val vm = HealthViewModel(repo, Clock.fixed(Instant.parse("2026-12-01T09:00:00Z"), ZoneOffset.UTC))
        compose.setContent { UniversalCgmTheme { MetricsTab(vm, english = false) } }
        val list = compose.onNode(hasScrollAction())

        fun rateWellbeing(stars: Int) {
            list.performScrollToNode(hasText("Общее самочувствие"))
            // The wellbeing card's button is the last «Добавить оценку» in the list.
            compose.onAllNodesWithText("Добавить оценку").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
            compose.onNodeWithContentDescription("$stars из 10").performClick()
            compose.onNodeWithText("Сохранить").performClick()
            compose.waitForIdle()
        }

        rateWellbeing(6)
        rateWellbeing(8)
        val saved = repo.stored.value.filter { it.metricId == "energy" }
        assertEquals(listOf(6, 8), saved.map { it.score }) // both kept, nothing replaced
        list.performScrollToNode(hasText("История: 2"))
        compose.onNodeWithText("История: 2").assertIsDisplayed()
    }
}

package org.universalcgm.sensorlab

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test

/** Launches the real MainActivity with the real AppContainer (Room, DataStore, drivers). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru")
class AppLaunchTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun onboardingThenDashboardThenEveryTab() {
        compose.onNodeWithText("Понимаю, продолжить").performScrollTo().performClick()
        // The dashboard is ready when its window selector shows up (owner redesign
        // 2026-11-26: no explanatory banner anymore — just value, chart, cards).
        compose.waitUntil(10_000) { compose.onAllNodesWithText("24 ч").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("24 ч").assertIsDisplayed()

        // «Данные» became «Журнал» (owner request 2026-11-30): one feed grouped by day,
        // filter chips instead of tabs — the search field only appears under «Глюкоза».
        compose.onNodeWithText("Журнал").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Все").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Глюкоза").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Поиск по заметке, значению или дате").fetchSemanticsNodes().isNotEmpty() }

        // Devices moved INTO settings (owner request 2026-11-26): open Настройки → Устройства.
        compose.onNodeWithText("Настройки").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Единицы").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Устройства").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Bluetooth LE").fetchSemanticsNodes().isNotEmpty() }
        // The device list is the LAST scrollable on the screen (the settings tabs share the
        // width since 2026-12-01, but a narrow screen may still make them scroll). While it
        // scrolls, Lazy recomposition replaces the list node — retry until the Libre 2
        // driver card is actually in the tree.
        compose.waitUntil(10_000) {
            val found = compose.onAllNodesWithText("FreeStyle Libre 2").fetchSemanticsNodes().isNotEmpty()
            if (!found) {
                runCatching {
                    val scrollables = compose.onAllNodes(hasScrollAction())
                    scrollables[scrollables.fetchSemanticsNodes().size - 1].performScrollToNode(hasText("FreeStyle Libre 2"))
                }
            }
            found
        }
    }
}

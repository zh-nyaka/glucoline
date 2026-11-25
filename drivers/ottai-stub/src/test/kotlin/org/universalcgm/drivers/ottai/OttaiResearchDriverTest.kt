package org.universalcgm.drivers.ottai

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.UnavailableReason
import org.universalcgm.drivers.api.DriverRegistry
import org.universalcgm.drivers.api.DriverResult
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OttaiResearchDriverTest {
    @Test
    fun everythingIsUnavailable() = runTest {
        val driver = OttaiResearchDriver(Clock.systemUTC())
        DriverRegistry(listOf(driver))
        assertTrue(driver.descriptor.capabilities.isEmpty())
        assertEquals(ConnectionState.Unavailable(UnavailableReason.NOT_IMPLEMENTED), driver.observeState().first())
        assertIs<DriverResult.Unsupported>(driver.start())
        assertIs<DriverResult.Unsupported>(driver.activate())
        assertIs<DriverResult.Unsupported>(driver.readHistory())
        assertTrue(driver.readings().toList().isEmpty())
    }
}

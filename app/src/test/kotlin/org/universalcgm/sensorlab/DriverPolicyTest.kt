package org.universalcgm.sensorlab

import org.universalcgm.core.model.Capability
import org.universalcgm.drivers.api.DriverRegistry
import kotlin.test.Test
import kotlin.test.assertTrue

class DriverPolicyTest {
    @Test
    fun v01PolicyForbidsActivationAndAlerts() {
        assertTrue(Capability.ACTIVATION in DriverRegistry.FORBIDDEN_IN_V01)
        assertTrue(Capability.ALERTS in DriverRegistry.FORBIDDEN_IN_V01)
    }
}

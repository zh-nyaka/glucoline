package org.universalcgm.drivers.libre2abbott

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AbbottBridgeResultTest {

    @Test
    fun `reading result is displayable when value non-zero and quality good`() {
        val r = AbbottBridgeResult(
            glucoseMgDl = 187, quality = 0, minuteId = 120, trend = 4,
            rateMgDlPerMin = 0.8, alarm = 0, esaMinutesToWait = 0, lsaDetected = false,
            historyMinutes = intArrayOf(), historyMgDl = intArrayOf(),
            historyQuality = intArrayOf(), newState = byteArrayOf(1),
        )
        assertTrue(r.hasReading)
    }

    @Test
    fun `state-only wrapper is not displayable`() {
        // The bridge wraps a state advance without a reading as 0 / -1.
        val r = AbbottBridgeResult(
            glucoseMgDl = 0, quality = -1, minuteId = 0, trend = 0,
            rateMgDlPerMin = 0.0, alarm = 0, esaMinutesToWait = 0, lsaDetected = false,
            historyMinutes = intArrayOf(), historyMgDl = intArrayOf(),
            historyQuality = intArrayOf(), newState = byteArrayOf(1),
        )
        assertFalse(r.hasReading)
    }

    @Test
    fun `zero glucose with good quality is not a reading`() {
        val r = AbbottBridgeResult(
            glucoseMgDl = 0, quality = 0, minuteId = 0, trend = 0,
            rateMgDlPerMin = 0.0, alarm = 0, esaMinutesToWait = 0, lsaDetected = false,
            historyMinutes = intArrayOf(), historyMgDl = intArrayOf(),
            historyQuality = intArrayOf(), newState = null,
        )
        assertFalse(r.hasReading)
    }
}

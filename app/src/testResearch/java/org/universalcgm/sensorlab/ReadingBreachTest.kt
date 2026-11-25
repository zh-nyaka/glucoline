package org.universalcgm.sensorlab

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pins the «Сканировать датчик» reading contract requested by the owner on 2026-11-25
 * ("добавь кнопку сканировать датчик… не трогай при последующих изменениях"), amended the
 * same day: breach hints (and alarms) must work **without calibration**. The reading screen
 * must show the current value, and its threshold-breach hint must behave exactly like this.
 */
class ReadingBreachTest {
    @Test
    fun `no estimate means no breach line`() {
        assertNull(readingBreach(null, 70.0, 180.0))
    }

    @Test
    fun `low value shows the low breach line even without calibration`() {
        assertEquals(R.string.ble_reading_below_low, readingBreach(69.0, 70.0, 180.0))
        assertEquals(R.string.ble_reading_below_low, readingBreach(70.0, 70.0, 180.0))
    }

    @Test
    fun `high value shows the high breach line even without calibration`() {
        assertEquals(R.string.ble_reading_above_high, readingBreach(181.0, 70.0, 180.0))
        assertEquals(R.string.ble_reading_above_high, readingBreach(180.0, 70.0, 180.0))
    }

    @Test
    fun `in range shows nothing`() {
        assertNull(readingBreach(100.0, 70.0, 180.0))
        assertNull(readingBreach(100.0, null, null))
    }

    @Test
    fun `one sided thresholds guard only their side`() {
        assertNull(readingBreach(60.0, null, 180.0))
        assertEquals(R.string.ble_reading_below_low, readingBreach(60.0, 70.0, null))
    }
}

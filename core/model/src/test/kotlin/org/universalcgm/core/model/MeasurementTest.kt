package org.universalcgm.core.model

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MeasurementTest {
    private fun base(source: MeasurementSource, quality: QualityStatus = QualityStatus.UNVERIFIED) = Measurement(
        id = UUID.randomUUID(),
        measuredAt = Instant.EPOCH,
        measuredAtOffset = null,
        receivedAt = Instant.EPOCH,
        valueMgDl = 100.0,
        sourceType = source,
        sourceDriverId = "x",
        qualityStatus = quality,
    )

    @Test
    fun sourcesMapToDistinctSampleKinds() {
        assertEquals(SampleKind.CAPILLARY_BLOOD, MeasurementSource.MANUAL_METER.sampleKind)
        assertEquals(SampleKind.INTERSTITIAL_FLUID, MeasurementSource.CGM.sampleKind)
        assertEquals(SampleKind.SYNTHETIC, MeasurementSource.DEMO.sampleKind)
        assertFalse(MeasurementSource.MANUAL_METER.isContinuous)
        assertTrue(MeasurementSource.CGM.isContinuous)
    }

    @Test
    fun trendOnlyAllowedOnVerifiedCgm() {
        assertFailsWith<IllegalArgumentException> { base(MeasurementSource.MANUAL_METER).copy(trend = TrendDirection.RISING) }
        assertFailsWith<IllegalArgumentException> { base(MeasurementSource.DEMO).copy(trend = TrendDirection.RISING) }
        assertFailsWith<IllegalArgumentException> { base(MeasurementSource.CGM).copy(trend = TrendDirection.RISING) }
        base(MeasurementSource.CGM, QualityStatus.VERIFIED).copy(trend = TrendDirection.RISING)
    }

    @Test
    fun notesOnlyOnManualEntries() {
        base(MeasurementSource.MANUAL_METER).copy(note = "после еды")
        assertFailsWith<IllegalArgumentException> { base(MeasurementSource.DEMO).copy(note = "x") }
    }

    @Test
    fun rejectsNonFiniteValues() {
        assertFailsWith<IllegalArgumentException> { base(MeasurementSource.MANUAL_METER).copy(valueMgDl = Double.NaN) }
    }
}

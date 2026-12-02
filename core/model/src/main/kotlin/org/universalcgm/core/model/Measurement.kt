package org.universalcgm.core.model

import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Where a value came from. Never conflate these in charts, statistics or exports. */
enum class MeasurementSource {
    /** Capillary blood glucose typed in by the user from a finger-stick meter. */
    MANUAL_METER,

    /** Synthetic data generated in demo mode. Never persisted, never exported. */
    DEMO,

    /** Interstitial glucose from a CGM driver. No driver produces this in v0.1. */
    CGM,
    ;

    val sampleKind: SampleKind
        get() = when (this) {
            MANUAL_METER -> SampleKind.CAPILLARY_BLOOD
            DEMO -> SampleKind.SYNTHETIC
            CGM -> SampleKind.INTERSTITIAL_FLUID
        }

    /** Continuous sources are drawn as lines (split at gaps); point sources as markers. */
    val isContinuous: Boolean get() = this != MANUAL_METER
}

enum class SampleKind { CAPILLARY_BLOOD, INTERSTITIAL_FLUID, SYNTHETIC }

/**
 * Quality semantics (see docs/ARCHITECTURE.md, "Data contract"):
 * - [VERIFIED]: produced by a driver whose decoding was verified against reference
 *   data on the same device/firmware variant and passed integrity checks.
 * - [UNVERIFIED]: plausible value that has not been machine-verified — every manual
 *   entry (the app cannot check what the user typed), every demo value, and CGM values
 *   computed from the user's own finger-stick calibration.
 * - [UNCALIBRATED]: CGM value converted with a **placeholder scale** because the user has
 *   not entered any finger-stick pair yet. It shows that data is flowing and its rough
 *   direction, but the absolute number can be far off; charted, never used for alarms.
 * - [STALE]: value that was already older than its source's freshness window when
 *   received (e.g. backfilled history). It may be charted but never shown as current.
 * - [INVALID]: failed validation (out of range, integrity error). Kept only for
 *   diagnostics; excluded from charts.
 */
enum class QualityStatus {
    VERIFIED, UNVERIFIED, UNCALIBRATED,
    /** Research CGM: the Abbott factory calibration produced this value (libre2-abbott bridge). */
    FACTORY,
    STALE, INVALID,
}

enum class TrendDirection {
    RISING_FAST, RISING, STABLE, FALLING, FALLING_FAST;

    companion object {
        /** Libre-style thresholds, mg/dL per minute. */
        fun fromRateMgDlPerMin(rate: Double): TrendDirection = when {
            rate >= 2.0 -> RISING_FAST
            rate >= 0.5 -> RISING
            rate <= -2.0 -> FALLING_FAST
            rate <= -0.5 -> FALLING
            else -> STABLE
        }

        /**
         * Libre-style arrow glyphs (owner request 2026-11-25): a 45° angle for a moderate
         * change, vertical for a fast change, horizontal for stable.
         */
        fun arrowGlyph(t: TrendDirection): String = when (t) {
            RISING_FAST -> "↑"
            RISING -> "↗"
            STABLE -> "→"
            FALLING -> "↘"
            FALLING_FAST -> "↓"
        }
    }
}

data class Measurement(
    val id: UUID,
    /** When the sample was taken (UTC instant). */
    val measuredAt: Instant,
    /** Offset of the user's clock when the sample was taken; used for local display/export. */
    val measuredAtOffset: ZoneOffset?,
    /** When the app received or the user saved the value (UTC instant). */
    val receivedAt: Instant,
    val valueMgDl: Double,
    val sourceType: MeasurementSource,
    val sourceDriverId: String,
    /** Pseudonymous sensor/session reference, never a raw serial number. */
    val sessionRef: String? = null,
    val qualityStatus: QualityStatus,
    val trend: TrendDirection? = null,
    val note: String? = null,
) {
    init {
        require(valueMgDl.isFinite()) { "valueMgDl must be finite" }
        require(
            trend == null || (sourceType == MeasurementSource.CGM &&
                (qualityStatus == QualityStatus.VERIFIED || qualityStatus == QualityStatus.FACTORY))
        ) {
            "trend is only allowed on factory-calibrated CGM readings"
        }
        require(note == null || sourceType == MeasurementSource.MANUAL_METER) { "notes are only for manual entries" }
        require(note == null || note.length <= MAX_NOTE_LENGTH) { "note too long" }
    }

    /**
     * Fit for charts and analyses: not [QualityStatus.INVALID] and inside [GlucoseBounds].
     * The bounds catch rows stored before a driver learned to reject impossible values
     * (owner's export 2026-12-01: two −0.5 mmol/L CGM rows from 2026-11-26 marked UNVERIFIED).
     */
    val usableForAnalysis: Boolean
        get() = qualityStatus != QualityStatus.INVALID && GlucoseBounds.contains(valueMgDl)

    companion object {
        const val MAX_NOTE_LENGTH = 500
        const val MANUAL_DRIVER_ID = "manual"
    }
}

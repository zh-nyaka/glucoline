package org.universalcgm.features.sensorlab

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.DriverError
import org.universalcgm.core.model.DriverMaturity
import org.universalcgm.core.model.TagCompatibility
import org.universalcgm.core.model.UnavailableReason
import org.universalcgm.core.model.VerificationStatus

@Composable
internal fun eventLabel(code: String): String {
    val res = when (code) {
        "nfc.armed" -> R.string.event_nfc_armed
        "nfc.tag_detected" -> R.string.event_nfc_tag_detected
        "nfc.timeout" -> R.string.event_nfc_timeout
        "nfc.disarmed" -> R.string.event_nfc_disarmed
        "nfc.stopped_on_background" -> R.string.event_nfc_stopped_on_background
        "nfc.no_hardware" -> R.string.event_nfc_no_hardware
        "nfc.disabled" -> R.string.event_nfc_disabled
        "nfc.no_foreground_activity" -> R.string.event_nfc_no_foreground_activity
        "nfc.enable_failed" -> R.string.event_nfc_enable_failed
        "nfc.snapshot_failed" -> R.string.event_nfc_snapshot_failed
        "nfc.patch_info" -> R.string.event_nfc_patch_info
        "ble.blocked" -> R.string.event_ble_blocked
        "ble.throttled" -> R.string.event_ble_throttled
        "ble.scan_started" -> R.string.event_ble_scan_started
        "ble.scan_finished" -> R.string.event_ble_scan_finished
        "ble.scan_failed" -> R.string.event_ble_scan_failed
        "ble.permission_revoked" -> R.string.event_ble_permission_revoked
        "permission.result" -> R.string.event_permission_result
        else -> null
    }
    return res?.let { stringResource(it) } ?: code
}

@Composable
internal fun severityLabel(s: DiagnosticSeverity): String = stringResource(
    when (s) {
        DiagnosticSeverity.INFO -> R.string.severity_info
        DiagnosticSeverity.WARNING -> R.string.severity_warning
        DiagnosticSeverity.ERROR -> R.string.severity_error
    },
)

@Composable
internal fun tagCompatibilityLabel(c: TagCompatibility): String = stringResource(
    when (c) {
        TagCompatibility.ISO15693_LIBRE_LIKE -> R.string.tag_libre_like
        TagCompatibility.ISO15693_OTHER -> R.string.tag_iso_other
        TagCompatibility.NOT_ISO15693 -> R.string.tag_not_iso
    },
)

@Composable
internal fun connectionStateLabel(s: ConnectionState): String = stringResource(
    when (s) {
        ConnectionState.Idle -> R.string.state_idle
        is ConnectionState.Unavailable -> when (s.reason) {
            UnavailableReason.NO_HARDWARE -> R.string.state_no_hardware
            UnavailableReason.DISABLED -> R.string.state_disabled
            UnavailableReason.PERMISSION_DENIED -> R.string.state_permission
            UnavailableReason.NOT_IMPLEMENTED -> R.string.state_not_implemented
        }
        ConnectionState.WaitingForTag -> R.string.state_waiting
        is ConnectionState.TagDetected -> R.string.state_tag_detected
        ConnectionState.GeneratingSynthetic -> R.string.state_generating
        is ConnectionState.Streaming -> R.string.state_streaming
        is ConnectionState.Failed -> if (s.error == DriverError.Timeout) R.string.state_timeout else R.string.state_failed
    },
)

@Composable
internal fun maturityLabel(m: DriverMaturity): String = stringResource(
    when (m) {
        DriverMaturity.RESEARCH_PLACEHOLDER -> R.string.maturity_research
        DriverMaturity.DIAGNOSTIC_ONLY -> R.string.maturity_diagnostic
        DriverMaturity.SYNTHETIC -> R.string.maturity_synthetic
        DriverMaturity.EXPERIMENTAL -> R.string.maturity_experimental
        DriverMaturity.VERIFIED -> R.string.maturity_verified
    },
)

@Composable
internal fun capabilityLabel(c: Capability): String = stringResource(
    when (c) {
        Capability.NFC_DISCOVERY -> R.string.cap_nfc_discovery
        Capability.NFC_READ -> R.string.cap_nfc_read
        Capability.ACTIVATION -> R.string.cap_activation
        Capability.BLE_STREAM -> R.string.cap_ble_stream
        Capability.HISTORY -> R.string.cap_history
        Capability.IMPORT -> R.string.cap_import
        Capability.ALERTS -> R.string.cap_alerts
    },
)

@Composable
internal fun verificationLabel(v: VerificationStatus): String = stringResource(
    when (v) {
        VerificationStatus.UNTESTED -> R.string.verification_untested
        VerificationStatus.PARTIALLY_TESTED -> R.string.verification_partial
        VerificationStatus.VERIFIED -> R.string.verification_verified
    },
)

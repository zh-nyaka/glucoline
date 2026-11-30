package org.universalcgm.drivers.libre2ble

import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.core.model.DiagnosticSink
import java.time.Clock

/**
 * The driver's diagnostic log: one place that stamps `ble.*` events with the clock and
 * forwards them to the exportable report (research builds pass the sink; the standard
 * build has none). Kept as a separate object so every driver collaborator (pipeline,
 * stream loop, NFC reader) logs identically — [DRY].
 */
internal class DriverEventLogger(
    private val clock: Clock,
    private val sink: DiagnosticSink?,
) {
    fun info(code: String, details: Map<String, String> = emptyMap()) =
        record(DiagnosticSeverity.INFO, code, details)

    fun warning(code: String, details: Map<String, String> = emptyMap()) =
        record(DiagnosticSeverity.WARNING, code, details)

    fun record(severity: DiagnosticSeverity, code: String, details: Map<String, String> = emptyMap()) {
        sink?.record(DiagnosticEvent(clock.instant(), DiagnosticCategory.BLE, severity, code, details))
    }
}

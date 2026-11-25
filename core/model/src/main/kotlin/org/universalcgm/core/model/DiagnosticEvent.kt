package org.universalcgm.core.model

import java.time.Instant

enum class DiagnosticCategory { NFC, BLE, PERMISSION, DRIVER, SYSTEM }

enum class DiagnosticSeverity { INFO, WARNING, ERROR }

/**
 * A diagnostic log entry. [code] is a stable machine-readable identifier mapped to a
 * localized string in UI. Details must never contain raw identifiers or payloads;
 * pseudonyms are allowed only under keys listed in [sensitiveKeys] so exports can drop them.
 */
data class DiagnosticEvent(
    val at: Instant,
    val category: DiagnosticCategory,
    val severity: DiagnosticSeverity,
    val code: String,
    val details: Map<String, String> = emptyMap(),
    val sensitiveKeys: Set<String> = emptySet(),
) {
    fun redacted(): DiagnosticEvent =
        copy(details = details.mapValues { (k, v) -> if (k in sensitiveKeys) REDACTED else v })

    companion object {
        const val REDACTED = "[redacted]"
    }
}

fun interface DiagnosticSink {
    fun record(event: DiagnosticEvent)
}

package org.universalcgm.core.export

import org.universalcgm.core.model.DiagnosticEvent
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * Plain-text diagnostic report for bug reports. Events never contain raw identifiers; with
 * [includePseudonyms] = false even per-install pseudonyms are replaced with "[redacted]".
 * No glucose values are included.
 */
object DiagnosticReportFormatter {
    const val FORMAT_VERSION = "1"

    fun format(
        events: List<DiagnosticEvent>,
        generatedAt: Instant,
        appVersion: String,
        androidSdk: Int,
        includePseudonyms: Boolean,
    ): String = buildString {
        appendLine("Universal CGM SensorLab — diagnostic report")
        appendLine("format: $FORMAT_VERSION")
        appendLine("generated_at_utc: ${DateTimeFormatter.ISO_INSTANT.format(generatedAt)}")
        appendLine("app_version: ${sanitize(appVersion)}")
        appendLine("android_sdk: $androidSdk")
        appendLine("pseudonyms: ${if (includePseudonyms) "included" else "redacted"}")
        appendLine("events: ${events.size}")
        appendLine("---")
        for (e in events.sortedBy { it.at }) {
            val shown = if (includePseudonyms) e else e.redacted()
            append(DateTimeFormatter.ISO_INSTANT.format(shown.at))
            append(' ').append(shown.severity.name)
            append(' ').append(shown.category.name)
            append(' ').append(sanitize(shown.code))
            for ((k, v) in shown.details.toSortedMap()) append(' ').append(sanitize(k)).append('=').append(sanitize(v))
            appendLine()
        }
    }

    /** Keeps each event on one line. */
    private fun sanitize(s: String): String = s.replace(Regex("""[\r\n\t]"""), " ")
}

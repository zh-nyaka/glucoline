package org.universalcgm.core.export

import org.universalcgm.core.model.DiagnosticEvent
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * Plain-text diagnostic report for bug reports. Events never contain raw identifiers; with
 * [includePseudonyms] = false even per-install pseudonyms are replaced with "[redacted]".
 * No glucose values are included — [dataSummary] carries counts only ([org.universalcgm.core.model.DataSufficiency]).
 */
object DiagnosticReportFormatter {
    const val FORMAT_VERSION = "1"

    fun format(
        events: List<DiagnosticEvent>,
        generatedAt: Instant,
        appVersion: String,
        androidSdk: Int,
        includePseudonyms: Boolean,
        /** «key: value» lines on how much data the analyses have (owner 2026-12-01). */
        dataSummary: List<String> = emptyList(),
    ): String = buildString {
        appendLine("GlucoLine — diagnostic report")
        appendLine("format: $FORMAT_VERSION")
        appendLine("generated_at_utc: ${DateTimeFormatter.ISO_INSTANT.format(generatedAt)}")
        appendLine("app_version: ${sanitize(appVersion)}")
        appendLine("android_sdk: $androidSdk")
        appendLine("pseudonyms: ${if (includePseudonyms) "included" else "redacted"}")
        dataSummary.forEach { appendLine(sanitize(it)) }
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

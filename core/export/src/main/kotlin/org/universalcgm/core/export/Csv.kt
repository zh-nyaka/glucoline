package org.universalcgm.core.export

/** Field separator plus decimal mark. */
enum class CsvDialect(val delimiter: Char, val decimalMark: Char) {
    /** RFC 4180: comma-separated, decimal point. LibreOffice, Google Sheets, pandas, R. */
    STANDARD(',', '.'),

    /** Semicolon-separated, decimal comma: what Excel with Russian regional settings expects. */
    EXCEL_RU(';', ','),
}

internal object Csv {
    /** RFC 4180 quoting. */
    fun escape(value: String, delimiter: Char): String {
        val needsQuotes = value.any { it == delimiter || it == '"' || it == '\n' || it == '\r' } ||
            value.startsWith(' ') || value.endsWith(' ')
        return if (needsQuotes) "\"" + value.replace("\"", "\"\"") + "\"" else value
    }

    /**
     * Prevents CSV/formula injection when a user-entered text cell is opened in a spreadsheet:
     * a leading =, +, -, @, tab or CR is neutralised with an apostrophe.
     */
    fun neutralizeFormula(value: String): String =
        if (value.isNotEmpty() && value[0] in FORMULA_TRIGGERS) "'$value" else value

    private val FORMULA_TRIGGERS = charArrayOf('=', '+', '-', '@', '\t', '\r')

    /**
     * Local time with offset; a fraction is always 3 digits (ISO_OFFSET_DATE_TIME wrote
     * «.56» for 560 ms — Python before 3.11 rejects that; audit 2026-12-02).
     */
    fun localTime(at: java.time.Instant, offset: java.time.ZoneOffset): String {
        val t = at.truncatedTo(java.time.temporal.ChronoUnit.MILLIS).atOffset(offset)
        return if (t.nano == 0) java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(t) else LOCAL_MS.format(t)
    }

    fun localTime(at: java.time.Instant, zone: java.time.ZoneId): String = localTime(at, zone.rules.getOffset(at))

    private val LOCAL_MS = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
}

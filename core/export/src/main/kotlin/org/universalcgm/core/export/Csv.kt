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
}

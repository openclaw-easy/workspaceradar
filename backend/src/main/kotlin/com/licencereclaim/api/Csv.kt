package com.licencereclaim.api

/**
 * Neutralises a possible CSV/formula injection, then applies RFC 4180 quoting -- in that
 * order (fix round finding 1). `primary_email` and `org_unit_path` come straight from
 * Directory data, which anyone who can create or rename a user or an OU can influence; a
 * value like `=HYPERLINK("http://evil.example","x")` needs no comma, quote or newline to
 * be dangerous, so RFC 4180 quoting alone -- which only prevents a field from splitting
 * into extra columns -- does nothing to stop it: a quoted cell still opens as a formula
 * once a spreadsheet reads it. This product's export is designed to be opened in a
 * spreadsheet and emailed around (see [ExportController]'s KDoc), so the realistic attack is an admin
 * double-clicking the download.
 *
 * Shared by every CSV export, and applied to every field, not just the two attacker-influenceable
 * ones today -- a column
 * added later should not require re-deriving this analysis.
 */
internal fun csvEscape(field: String): String {
    val neutralised = neutraliseFormula(field)
    return if (neutralised.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
        "\"" + neutralised.replace("\"", "\"\"") + "\""
    } else {
        neutralised
    }
}

/** OWASP's standard CSV-injection mitigation: a field beginning with a character a
 *  spreadsheet would interpret as starting a formula (`=`, `+`, `-`, `@`) or that Excel
 *  also treats specially at the start of a cell (tab, carriage return) is prefixed with a
 *  literal apostrophe, forcing it to be read as text. */
private fun neutraliseFormula(field: String): String =
    if (field.isNotEmpty() && field[0] in FORMULA_TRIGGER_CHARS) "'$field" else field

private val FORMULA_TRIGGER_CHARS = charArrayOf('=', '+', '-', '@', '\t', '\r')

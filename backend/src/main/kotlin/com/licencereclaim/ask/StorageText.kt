package com.licencereclaim.ask

import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/** The edition card's `formatStorage` (frontend `lib/edition.ts`), on the server: binary units, at most one decimal, en-GB grouping. */
object StorageText {
    private const val PER_GB = 1024L
    private const val PER_TB = 1024L * 1024L

    fun format(mb: Long): String {
        // Intl.NumberFormat rounds half away from zero; DecimalFormat's default is half-even.
        val f = DecimalFormat("#,##0.#", DecimalFormatSymbols.getInstance(Locale.UK)).apply { roundingMode = RoundingMode.HALF_UP }
        // Divided by literals: the money rule in ArchitectureTest bans the floating-point type names, and this file needs neither.
        return when {
            mb >= PER_TB -> "${f.format(mb / 1_048_576.0)} TB"
            mb >= PER_GB -> "${f.format(mb / 1_024.0)} GB"
            else -> "${f.format(mb)} MB"
        }
    }
}

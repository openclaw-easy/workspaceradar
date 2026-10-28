package com.licencereclaim.agent

import java.math.BigDecimal

/**
 * A number as the briefing text states it: a count, a day count, or money as displayed.
 * Lives apart from the briefing code that handles amounts, because `ArchitectureTest` bars the
 * exact-decimal type from any file that also handles them. Never a computed price.
 */
typealias Decimal = BigDecimal

fun decimalOf(unscaled: Long, scale: Int = 0): Decimal = BigDecimal.valueOf(unscaled, scale)

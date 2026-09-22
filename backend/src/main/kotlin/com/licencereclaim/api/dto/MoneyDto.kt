package com.licencereclaim.api.dto

import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money

/**
 * Money on the wire, and the only shape it is ever allowed to take: integer minor units plus
 * an explicit currency, e.g. `{ "minorUnits": 91690, "currency": "EUR" }`. Never a decimal
 * number, never a formatted string alone -- the client formats; this carries the integer. Kept
 * to exactly those two fields, on purpose, so it never grows an inexact numeric type by
 * accident.
 */
data class MoneyDto(val minorUnits: Long, val currency: Currency)

fun Money.toDto() = MoneyDto(minorUnits, currency)

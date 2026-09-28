package com.licencereclaim.money

import java.util.Locale

/**
 * Money as a reader outside the app sees it: "4,180.00", grouped whole units and two decimals,
 * the same as the dashboard's `formatMoney`. The currency is stated once beside it by the caller.
 */
object MoneyText {
    fun grouped(minorUnits: Long): String =
        String.format(Locale.UK, "%,d.%02d", minorUnits / 100, minorUnits % 100)
}

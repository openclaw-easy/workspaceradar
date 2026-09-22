package com.licencereclaim.money

import java.util.Locale

enum class Currency { EUR, USD, GBP }

/**
 * An amount of money in integer minor units (cents). No floating point ever
 * enters the money path -- see the spec's data model section.
 */
data class Money(val minorUnits: Long, val currency: Currency) {

    init {
        require(minorUnits >= 0) { "money cannot be negative: $minorUnits" }
    }

    operator fun plus(other: Money): Money {
        require(currency == other.currency) {
            "cannot add different currency: $currency and ${other.currency}"
        }
        return Money(Math.addExact(minorUnits, other.minorUnits), currency)
    }

    operator fun times(count: Int): Money {
        require(count >= 0) { "count cannot be negative: $count" }
        return Money(Math.multiplyExact(minorUnits, count.toLong()), currency)
    }

    fun format(): String =
        String.format(Locale.ROOT, "%d.%02d %s", minorUnits / 100, minorUnits % 100, currency)

    companion object {
        fun zero(currency: Currency) = Money(0, currency)
    }
}

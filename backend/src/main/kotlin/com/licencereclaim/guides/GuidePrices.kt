package com.licencereclaim.guides

import com.licencereclaim.persistence.ListPriceSeeder
import com.licencereclaim.pricing.ListPricePlan
import java.time.LocalDate

/** The three Business editions, which are the ones Google publishes a price for. */
enum class Edition(val key: String, val skuId: String) {
    STARTER("starter", "1010020027"),
    STANDARD("standard", "1010020028"),
    PLUS("plus", "1010020025"),
    ;

    companion object {
        fun of(key: String?): Edition? = entries.firstOrNull { it.key == key }
    }
}

/** One edition's standard EUR list price per user and month, in cents, on each plan. */
data class EditionPrice(val edition: Edition, val name: String, val annualMinor: Long, val flexibleMinor: Long) {
    fun minor(plan: ListPricePlan): Long = if (plan == ListPricePlan.ANNUAL) annualMinor else flexibleMinor
}

/**
 * The prices the guides show, read from the same table the product prices seats with
 * (`pricing/google-workspace-list-prices.csv`), so a guide can never quote a different figure from
 * the product, and a re-captured price updates both. Per edition and plan, the newest row wins.
 */
class GuidePrices internal constructor(rows: List<ListPriceSeeder.Row>) {

    val editions: List<EditionPrice>

    /** The newest capture date among the rows shown: the "as of" date a reader sees. */
    val asOf: LocalDate

    init {
        val eur = rows.filter { it.currency == "EUR" }
        fun newest(edition: Edition, plan: ListPricePlan) =
            requireNotNull(eur.filter { it.skuId == edition.skuId && it.plan == plan }.maxByOrNull { it.effectiveFrom }) {
                "the guides need a EUR $plan list price for ${edition.name}, and the price table has none"
            }
        val chosen = Edition.entries.map { it to (newest(it, ListPricePlan.ANNUAL) to newest(it, ListPricePlan.FLEXIBLE)) }
        editions = chosen.map { (edition, rows) ->
            EditionPrice(edition, rows.first.skuName, rows.first.monthlyMinor, rows.second.monthlyMinor)
        }
        asOf = chosen.flatMap { listOf(it.second.first.effectiveFrom, it.second.second.effectiveFrom) }.max()
    }

    fun of(edition: Edition): EditionPrice = editions.first { it.edition == edition }

    /** How much cheaper annual is than Flexible, in whole per cent, rounded down so it is never overstated. */
    fun annualSavingPercent(edition: Edition): Long = of(edition).let { (it.flexibleMinor - it.annualMinor) * 100 / it.flexibleMinor }

    companion object {
        fun load(): GuidePrices {
            val csv = requireNotNull(GuidePrices::class.java.classLoader.getResource(ListPriceSeeder.RESOURCE)) {
                "missing ${ListPriceSeeder.RESOURCE}"
            }.readText()
            return GuidePrices(ListPriceSeeder.parse(csv))
        }
    }
}

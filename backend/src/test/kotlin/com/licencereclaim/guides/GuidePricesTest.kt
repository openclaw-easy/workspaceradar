package com.licencereclaim.guides

import com.licencereclaim.persistence.ListPriceSeeder
import com.licencereclaim.pricing.ListPricePlan
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.LocalDate

class GuidePricesTest {

    @Test
    fun `the shipped table gives every Business edition both prices, the newest capture date, and Google's 16 percent`() {
        val prices = GuidePrices.load()
        val csv = ListPriceSeeder.parse(javaClass.classLoader.getResource(ListPriceSeeder.RESOURCE)!!.readText())

        Edition.entries.forEach { edition ->
            val newest = { plan: ListPricePlan ->
                csv.filter { it.skuId == edition.skuId && it.plan == plan && it.currency == "EUR" }.maxBy { it.effectiveFrom }.monthlyMinor
            }
            assertThat(prices.of(edition).annualMinor).isEqualTo(newest(ListPricePlan.ANNUAL))
            assertThat(prices.of(edition).flexibleMinor).isEqualTo(newest(ListPricePlan.FLEXIBLE))
            // Google's own toggle says "Save 16%"; rounding down never claims more.
            assertThat(prices.annualSavingPercent(edition)).isEqualTo(16)
        }
        assertThat(prices.asOf).isEqualTo(csv.maxOf { it.effectiveFrom })
        assertThat(prices.editions.map { it.name }).containsExactly("Business Starter", "Business Standard", "Business Plus")
    }

    @Test
    fun `a re-captured price replaces the older one on the guides too`() {
        val prices = GuidePrices(
            Edition.entries.flatMap { listOf(row(it, 100, ListPricePlan.ANNUAL, 1), row(it, 200, ListPricePlan.FLEXIBLE, 1)) } +
                row(Edition.PLUS, 150, ListPricePlan.ANNUAL, 20),
        )

        assertThat(prices.of(Edition.PLUS).annualMinor).isEqualTo(150)
        assertThat(prices.of(Edition.STARTER).annualMinor).isEqualTo(100)
        assertThat(prices.asOf).isEqualTo(LocalDate.of(2026, 10, 20))
    }

    @Test
    fun `an edition with no price stops the app rather than showing an empty cell`() {
        val rows = listOf(row(Edition.STARTER, 100, ListPricePlan.ANNUAL, 1))
        assertThatThrownBy { GuidePrices(rows) }.hasMessageContaining("FLEXIBLE")
    }

    @Test
    fun `other currencies are never shown as euros`() {
        val rows = Edition.entries.flatMap { listOf(row(it, 100, ListPricePlan.ANNUAL, 1), row(it, 200, ListPricePlan.FLEXIBLE, 1)) } +
            row(Edition.STARTER, 999, ListPricePlan.ANNUAL, 30).copy(currency = "USD")

        assertThat(GuidePrices(rows).of(Edition.STARTER).annualMinor).isEqualTo(100)
    }

    private fun row(edition: Edition, minor: Long, plan: ListPricePlan, day: Int) = ListPriceSeeder.Row(
        skuId = edition.skuId,
        skuName = edition.name,
        currency = "EUR",
        monthlyMinor = minor,
        source = "test",
        effectiveFrom = LocalDate.of(2026, 10, day),
        plan = plan,
    )
}

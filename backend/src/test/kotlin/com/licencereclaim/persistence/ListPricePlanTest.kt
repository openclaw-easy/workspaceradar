package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceOverride
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate
import java.util.UUID

/**
 * The shipped price table, read the way every pricing path reads it
 * ([SkuPriceRepository.listPrices] then [PricingEngine]): which figure a tenant on each plan gets
 * for Business Starter. Unlike [ListPriceSeederTest] this pins amounts on purpose -- they are
 * the figures read off Google's page on 2026-10-10 (Annual toggle on: 6.80; off: 8.10), and
 * this is the test that says the product shows them. Edit it when Google reprices.
 */
class ListPricePlanTest(
    @Autowired val seeder: ListPriceSeeder,
    @Autowired val prices: SkuPriceRepository,
) : PostgresTestBase() {

    private val captured = LocalDate.of(2026, 10, 10)
    private val starter = "1010020027"
    private val engine = PricingEngine()

    private fun starterFor(plan: PlanType, overrides: Map<String, PriceOverride> = emptyMap()) =
        prices.listPrices(Currency.EUR, plan, captured).let { rows ->
            engine.price(UUID.randomUUID(), starter, Currency.EUR, overrides, rows, captured) to
                rows.filter { it.skuId == starter }.maxWith(compareBy({ it.effectiveFrom }, { it.source })).source
        }

    @Test
    fun `a Flexible tenant is priced at Google's Flexible rate, and the source says so`() {
        seeder.seed()

        val (priced, source) = starterFor(PlanType.FLEXIBLE)

        assertThat(priced.monthlyAmount).isEqualTo(Money(810, Currency.EUR))
        assertThat(priced.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        assertThat(source).contains("flexible").contains("2026-10-10").doesNotContain("annual-commitment")
    }

    @Test
    fun `an annual tenant is priced at the annual-commitment rate`() {
        seeder.seed()

        val (priced, source) = starterFor(PlanType.ANNUAL_COMMITMENT)

        assertThat(priced.monthlyAmount).isEqualTo(Money(680, Currency.EUR))
        assertThat(priced.provenance).isEqualTo(PriceProvenance.LIST_PRICE_ESTIMATE)
        assertThat(source).contains("annual-commitment").doesNotContain("flexible")
    }

    /** The lower of the two: never overstate a saving for a tenant whose plan we do not know. */
    @Test
    fun `a tenant that has not declared its plan is priced at the annual rate`() {
        seeder.seed()

        assertThat(starterFor(PlanType.UNKNOWN).first.monthlyAmount).isEqualTo(Money(680, Currency.EUR))
    }

    @Test
    fun `a declared price wins over either plan's list price`() {
        seeder.seed()
        val declared = mapOf(starter to PriceOverride(starter, Money(500, Currency.EUR)))

        PlanType.entries.forEach { plan ->
            val priced = starterFor(plan, declared).first
            assertThat(priced.monthlyAmount).describedAs("$plan").isEqualTo(Money(500, Currency.EUR))
            assertThat(priced.provenance).isEqualTo(PriceProvenance.ADMIN_DECLARED)
        }
    }
}

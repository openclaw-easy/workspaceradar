package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.money.Currency
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate

/**
 * README known gap 1. These tests cover the *mechanism* -- that a maintained price table loads,
 * loads once, and carries its provenance. They deliberately do NOT assert specific euro
 * amounts: the amounts are data that changes when Google reprices, and a test that pins them
 * would have to be edited on every capture, which is how a test stops being a check and starts
 * being a copy of the thing it is checking. What must never change is that every row is
 * traceable and that re-running the seeder cannot double-count.
 */
class ListPriceSeederTest(
    @Autowired val seeder: ListPriceSeeder,
    @Autowired val prices: SkuPriceRepository,
) : PostgresTestBase() {

    private val wellAfterAnyEffectiveDate = LocalDate.of(2099, 1, 1)

    @Test
    fun `seeding loads the maintained price table`() {
        val inserted = seeder.seed()

        assertThat(inserted).describedAs("the shipped file must not be empty").isGreaterThan(0)
        val loaded = prices.listPrices(Currency.EUR, wellAfterAnyEffectiveDate)
        assertThat(loaded).hasSize(inserted)
        assertThat(loaded).allSatisfy {
            assertThat(it.monthlyPrice.minorUnits)
                .describedAs("a zero or negative list price is never a real published price")
                .isGreaterThan(0)
            assertThat(it.skuId).matches("\\d+")
        }
    }

    @Test
    fun `every seeded row says where it came from`() {
        seeder.seed()

        assertThat(prices.listPrices(Currency.EUR, wellAfterAnyEffectiveDate)).allSatisfy {
            assertThat(it.source)
                .describedAs("Rule 9: a figure on screen must be walkable back to a published page")
                .isEqualTo(ListPriceSeeder.SOURCE)
            assertThat(it.source).contains("workspace.google.com")
        }
    }

    @Test
    fun `seeding twice inserts nothing the second time`() {
        val first = seeder.seed()
        val second = seeder.seed()

        assertThat(first).isGreaterThan(0)
        assertThat(second).describedAs("a restart must not duplicate the table").isZero()
        assertThat(prices.listPrices(Currency.EUR, wellAfterAnyEffectiveDate)).hasSize(first)
    }

    @Test
    fun `a price is not visible before the date it took effect`() {
        seeder.seed()
        val earliest = prices.listPrices(Currency.EUR, wellAfterAnyEffectiveDate)
            .minOf { it.effectiveFrom }

        assertThat(prices.listPrices(Currency.EUR, earliest.minusDays(1)))
            .describedAs("a scan from before a reprice must still resolve the old price, not the new one")
            .isEmpty()
    }

    @Test
    fun `comments and blank lines are not prices`() {
        val parsed = ListPriceSeeder.parse(
            """
            # a comment
            1010020027,Business Starter,EUR,680,2026-09-23

               # an indented comment
            1010020028,Business Standard,EUR,1360,2026-09-23
            """.trimIndent(),
        )

        assertThat(parsed).hasSize(2)
        assertThat(parsed.map { it.skuId }).containsExactly("1010020027", "1010020028")
        assertThat(parsed.map { it.monthlyMinor }).containsExactly(680L, 1360L)
    }

    @Test
    fun `a malformed row is rejected loudly rather than silently priced wrong`() {
        assertThatThrownBy { ListPriceSeeder.parse("1010020027,Business Starter,EUR,680") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("malformed list-price row")

        assertThatThrownBy { ListPriceSeeder.parse("1010020027,Business Starter,EUR,not-a-number,2026-09-23") }
            .isInstanceOf(NumberFormatException::class.java)
    }

    @Test
    fun `the shipped file prices only SKUs that have a published price`() {
        val parsed = ListPriceSeeder.parse(
            ListPriceSeeder::class.java.classLoader
                .getResourceAsStream(ListPriceSeeder.RESOURCE)!!.bufferedReader().readText(),
        )

        // Enterprise is "contact sales" and Frontline publishes no per-seat figure. A row for
        // either could only be a guess, and an UNPRICED seat -- which the product counts and
        // shows as its own category -- is the honest alternative. See the data file's header.
        val unpublished = setOf("1010020026", "1010020020", "1010020030", "1010020031", "1010020034")
        assertThat(parsed.map { it.skuId }).doesNotContainAnyElementsOf(unpublished)
    }
}

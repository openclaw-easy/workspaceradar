package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.money.Currency
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.io.File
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
    @Autowired val jdbc: JdbcClient,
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

    /**
     * Confirmed 2026-10-02: the seeded EUR figures are Google's annual-commitment rates. The
     * provenance must say so, and must never again claim the flexible plan (Rules 3 and 9).
     */
    @Test
    fun `the provenance names the annual-commitment plan, the page and the confirmation date`() {
        assertThat(ListPriceSeeder.SOURCE)
            .contains("workspace.google.com/intl/en_ie/pricing.html")
            .contains("annual-commitment")
            .contains("EUR")
            .contains("2026-10-02")
            .doesNotContainIgnoringCase("flexible")
    }

    @Test
    fun `V14 relabels rows seeded under the old flexible label, and only those`() {
        insert("1010020027", 680, ListPriceSeeder.PREVIOUS_SOURCE)
        insert("1010020028", 1360, "fixture")

        runV14()

        assertThat(sources()).containsExactlyInAnyOrder(
            "1010020027" to ListPriceSeeder.SOURCE,
            "1010020028" to "fixture",
        )
        // The relabelled row is exactly what the seeder writes, so it adds no second copy of it.
        seeder.seed()
        assertThat(sources().filter { it.first == "1010020027" })
            .describedAs("one price per SKU, not a flexible-labelled copy beside the annual one")
            .containsExactly("1010020027" to ListPriceSeeder.SOURCE)
    }

    @Test
    fun `V14 drops the mislabelled copy when the correctly labelled row already exists`() {
        insert("1010020027", 680, ListPriceSeeder.PREVIOUS_SOURCE)
        insert("1010020027", 680, ListPriceSeeder.SOURCE)

        runV14()

        assertThat(sources()).containsExactly("1010020027" to ListPriceSeeder.SOURCE)
    }

    private fun insert(skuId: String, minor: Long, source: String) {
        jdbc.sql(
            """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
               values (?, 'EUR', ?, ?, ?)""",
        ).params(skuId, minor, source, LocalDate.of(2026, 9, 23)).update()
    }

    private fun sources(): List<Pair<String, String>> =
        jdbc.sql("select sku_id, source from sku_price")
            .query { rs, _ -> rs.getString("sku_id") to rs.getString("source") }.list()

    /** Flyway already ran V14 on an empty table; this replays it against rows a dev DB could hold. */
    private fun runV14() {
        File("src/main/resources/db/migration/V14__list_price_source_annual.sql").readText()
            .replace(Regex("--[^\\n]*"), "")
            .split(";").map(String::trim).filter(String::isNotEmpty)
            .forEach { jdbc.sql(it).update() }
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
            1010020027,Business Starter,EUR,680,2026-09-23,ANNUAL

               # an indented comment
            1010020028,Business Standard,EUR,1360,2026-09-23,ANNUAL
            """.trimIndent(),
        )

        assertThat(parsed).hasSize(2)
        assertThat(parsed.map { it.skuId }).containsExactly("1010020027", "1010020028")
        assertThat(parsed.map { it.monthlyMinor }).containsExactly(680L, 1360L)
    }

    @Test
    fun `a malformed row is rejected loudly rather than silently priced wrong`() {
        assertThatThrownBy { ListPriceSeeder.parse("1010020027,Business Starter,EUR,680,2026-09-23") }
            .describedAs("a row that does not say which plan its price is for")
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("malformed list-price row")

        assertThatThrownBy { ListPriceSeeder.parse("1010020027,Business Starter,EUR,not-a-number,2026-09-23,ANNUAL") }
            .isInstanceOf(NumberFormatException::class.java)
    }

    /**
     * `sku_price` has no plan column, and every reader treats its rows as annual-commitment
     * rates (the seeder stamps one annual [ListPriceSeeder.SOURCE] on all of them). A Flexible
     * row added to the file would be labelled annual and priced against annual tenants, so the
     * seeder refuses it -- failing startup -- until the table can tell the two apart.
     */
    @Test
    fun `a row for any plan but annual is refused until sku_price models the plan`() {
        listOf("FLEXIBLE", "flexible", "MONTHLY", "").forEach { plan ->
            assertThatThrownBy { ListPriceSeeder.parse("1010020027,Business Starter,EUR,816,2026-10-02,$plan") }
                .describedAs(plan)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("ANNUAL")
                .hasMessageContaining("sku_price")
        }
        assertThat(ListPriceSeeder.parse("1010020027,Business Starter,EUR,680,2026-09-23,ANNUAL").single().source)
            .isEqualTo(ListPriceSeeder.SOURCE)
    }

    @Test
    fun `every row of the shipped file says it is an annual-commitment price`() {
        val text = ListPriceSeeder::class.java.classLoader.getResourceAsStream(ListPriceSeeder.RESOURCE)!!.bufferedReader().readText()
        val rows = text.lines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }

        assertThat(rows).isNotEmpty().allSatisfy { assertThat(it.split(",").last().trim()).isEqualTo("ANNUAL") }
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

package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.ListPricePlan
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.pricing.SkuPrice
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.io.File
import java.time.LocalDate
import java.util.UUID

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

    /** Every row in EUR, both plans: an annual tenant's rows plus a Flexible tenant's. */
    private fun allEur(asOf: LocalDate = wellAfterAnyEffectiveDate) =
        prices.listPrices(Currency.EUR, PlanType.ANNUAL_COMMITMENT, asOf) + prices.listPrices(Currency.EUR, PlanType.FLEXIBLE, asOf)

    @Test
    fun `seeding loads the maintained price table`() {
        val inserted = seeder.seed()

        assertThat(inserted).describedAs("the shipped file must not be empty").isGreaterThan(0)
        val loaded = allEur()
        assertThat(loaded).hasSize(inserted)
        assertThat(loaded.map { it.plan }.toSet()).containsExactlyInAnyOrder(ListPricePlan.ANNUAL, ListPricePlan.FLEXIBLE)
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

        assertThat(allEur()).allSatisfy {
            assertThat(it.source)
                .describedAs("Rule 9: a figure on screen must be walkable back to a published page")
                .startsWith("workspace.google.com/intl/en_ie/pricing.html:")
                .contains(":EUR:")
            when (it.plan) {
                ListPricePlan.ANNUAL -> assertThat(it.source).contains("annual-commitment").doesNotContain("flexible")
                ListPricePlan.FLEXIBLE -> assertThat(it.source).contains("flexible").doesNotContain("annual-commitment")
            }
        }
        // The rows first captured 2026-09-23 keep the label they were first seeded under, byte
        // for byte: it is part of the key, and a new label would be a second copy of each price.
        assertThat(allEur().filter { it.effectiveFrom == LocalDate.of(2026, 9, 23) }.map { it.source }.toSet())
            .containsExactly(ListPriceSeeder.SOURCE)
    }

    /**
     * Confirmed 2026-10-02: the seeded EUR figures are Google's annual-commitment rates. The
     * provenance must say so, and must never again claim the flexible plan (Rules 3 and 9).
     */
    @Test
    fun `the first-capture provenance names the annual-commitment plan, the page and the confirmation date`() {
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
        // (The 2026-10-10 captures are rows of their own, with their own labels.)
        assertThat(sources().filter { it.first == "1010020027" && !it.second.endsWith(":2026-10-10") })
            .describedAs("one 2026-09-23 price per SKU, not a flexible-labelled copy beside the annual one")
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
        assertThat(allEur()).hasSize(first)
    }

    @Test
    fun `a price is not visible before the date it took effect`() {
        seeder.seed()
        val earliest = allEur().minOf { it.effectiveFrom }

        assertThat(allEur(earliest.minusDays(1)))
            .describedAs("a scan from before a reprice must still resolve the old price, not the new one")
            .isEmpty()
        // The Flexible rows were captured 2026-10-10: a Flexible tenant has none before that day.
        assertThat(prices.listPrices(Currency.EUR, PlanType.FLEXIBLE, LocalDate.of(2026, 10, 9))).isEmpty()
    }

    @Test
    fun `comments and blank lines are not prices`() {
        val parsed = ListPriceSeeder.parse(
            """
            # a comment
            1010020027,Business Starter,EUR,680,2026-09-23,ANNUAL,$ANNUAL_SOURCE

               # an indented comment
            1010020028,Business Standard,EUR,1360,2026-09-23,ANNUAL,$ANNUAL_SOURCE
            """.trimIndent(),
        )

        assertThat(parsed).hasSize(2)
        assertThat(parsed.map { it.skuId }).containsExactly("1010020027", "1010020028")
        assertThat(parsed.map { it.monthlyMinor }).containsExactly(680L, 1360L)
    }

    @Test
    fun `a malformed row is rejected loudly rather than silently priced wrong`() {
        assertThatThrownBy { ListPriceSeeder.parse("1010020027,Business Starter,EUR,680,2026-09-23,ANNUAL") }
            .describedAs("a row that does not say where its price came from")
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("malformed list-price row")

        assertThatThrownBy { ListPriceSeeder.parse("1010020027,Business Starter,EUR,not-a-number,2026-09-23,ANNUAL,$ANNUAL_SOURCE") }
            .isInstanceOf(NumberFormatException::class.java)
    }

    @Test
    fun `a row's plan is ANNUAL or FLEXIBLE, spelled exactly, and its source must name that plan`() {
        listOf("flexible", "MONTHLY", "").forEach { plan ->
            assertThatThrownBy { ListPriceSeeder.parse("1010020027,Business Starter,EUR,816,2026-10-02,$plan,$ANNUAL_SOURCE") }
                .describedAs(plan)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("plan")
        }
        // A source that names the other plan, no plan, another currency, or no Google page.
        listOf(
            "1010020027,Business Starter,EUR,680,2026-10-10,ANNUAL,$FLEXIBLE_SOURCE",
            "1010020027,Business Starter,EUR,680,2026-10-10,ANNUAL,workspace.google.com/intl/en_ie/pricing.html:standard:EUR:2026-10-10",
            "1010020027,Business Starter,EUR,680,2026-10-10,ANNUAL,${ANNUAL_SOURCE.replace(":EUR:", ":USD:")}",
            "1010020027,Business Starter,EUR,680,2026-10-10,ANNUAL,somewhere:annual-commitment-standard:EUR:2026-10-10",
        ).forEach { row ->
            assertThatThrownBy { ListPriceSeeder.parse(row) }.describedAs(row)
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("source")
        }
        val pair = ListPriceSeeder.parse(
            "1010020027,Business Starter,EUR,680,2026-10-10,ANNUAL,$ANNUAL_SOURCE\n" +
                "1010020027,Business Starter,EUR,810,2026-10-10,FLEXIBLE,$FLEXIBLE_SOURCE",
        )
        assertThat(pair.map { it.plan }).containsExactly(ListPricePlan.ANNUAL, ListPricePlan.FLEXIBLE)
        assertThat(pair.map { it.source }).containsExactly(ANNUAL_SOURCE, FLEXIBLE_SOURCE)
    }

    /**
     * The rolling-deploy guard. A release from before V20 reads every row whatever its plan and
     * picks the latest `effective_from`, then the greatest `source`; a Flexible row that could
     * win that pick would price its annual tenants at the Flexible rate. So a Flexible row with
     * no annual twin at the same date whose source sorts after it fails startup.
     */
    @Test
    fun `a flexible row without an annual twin that an old release would pick instead is refused`() {
        listOf(
            // No annual row at all.
            "1010020027,Business Starter,EUR,810,2026-10-10,FLEXIBLE,$FLEXIBLE_SOURCE",
            // An annual row, but an earlier one: the Flexible row is the latest, so it would win.
            "1010020027,Business Starter,EUR,680,2026-09-23,ANNUAL,${ListPriceSeeder.SOURCE}\n" +
                "1010020027,Business Starter,EUR,810,2026-10-10,FLEXIBLE,$FLEXIBLE_SOURCE",
            // Same date, but its source sorts first, so the Flexible row wins the tie-break.
            "1010020027,Business Starter,EUR,680,2026-10-10,ANNUAL,workspace.google.com/intl/en_ie/pricing.html:annual-commitment-standard:EUR:2026-10-10\n" +
                "1010020027,Business Starter,EUR,810,2026-10-10,FLEXIBLE,workspace.google.com/intl/en_ie/pricing.html:flexible-standard:EUR:2026-10-10",
            // A twin for another SKU is no twin.
            "1010020028,Business Standard,EUR,1360,2026-10-10,ANNUAL,$ANNUAL_SOURCE\n" +
                "1010020027,Business Starter,EUR,810,2026-10-10,FLEXIBLE,$FLEXIBLE_SOURCE",
        ).forEach { text ->
            assertThatThrownBy { ListPriceSeeder.parse(text) }.describedAs(text)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessageContaining("before V20")
        }
    }

    @Test
    fun `the shipped file has both plans, and every flexible row has its annual twin`() {
        val parsed = ListPriceSeeder.parse(shippedFile())

        assertThat(parsed.map { it.plan }.toSet()).containsExactlyInAnyOrder(ListPricePlan.ANNUAL, ListPricePlan.FLEXIBLE)
        // parse() enforces the twin rule; this pins that the file it shipped with passed it.
        parsed.filter { it.plan == ListPricePlan.FLEXIBLE }.forEach { f ->
            assertThat(parsed).anySatisfy {
                assertThat(it.plan).isEqualTo(ListPricePlan.ANNUAL)
                assertThat(it.skuId to it.effectiveFrom).isEqualTo(f.skuId to f.effectiveFrom)
                assertThat(it.source).isGreaterThan(f.source)
            }
        }
    }

    /**
     * The old release's read, replayed: its query had no plan column, and [PricingEngine] (whose
     * pick is unchanged, and which the old Settings, edition-fit and unassigned readers copy) took
     * the latest row by `(effective_from, source)`. Against everything the new seeder writes, it
     * must land on the annual rate for every SKU, on every date -- never the Flexible one.
     */
    @Test
    fun `a release from before V20 still prices every tenant at the annual rate`() {
        seeder.seed()
        val annual = prices.listPrices(Currency.EUR, PlanType.ANNUAL_COMMITMENT, wellAfterAnyEffectiveDate)
        val flexible = prices.listPrices(Currency.EUR, PlanType.FLEXIBLE, wellAfterAnyEffectiveDate)
        assertThat(flexible).describedAs("the test needs Flexible rows to be meaningful").isNotEmpty()

        listOf(LocalDate.of(2026, 9, 23), LocalDate.of(2026, 10, 9), LocalDate.of(2026, 10, 10), wellAfterAnyEffectiveDate).forEach { asOf ->
            val oldRows = jdbc.sql(
                // V1's select, verbatim: no plan column, no plan filter.
                """select sku_id, currency, monthly_list_price_minor, source, effective_from
                   from sku_price
                   where currency = ? and effective_from <= ?
                   order by effective_from, source""",
            ).params("EUR", asOf).query { rs, _ ->
                SkuPrice(
                    skuId = rs.getString("sku_id"),
                    monthlyPrice = Money(rs.getLong("monthly_list_price_minor"), Currency.EUR),
                    source = rs.getString("source"),
                    effectiveFrom = rs.getDate("effective_from").toLocalDate(),
                )
            }.list()
            annual.map { it.skuId }.toSet().forEach { sku ->
                val picked = PricingEngine().price(UUID.randomUUID(), sku, Currency.EUR, emptyMap(), oldRows, asOf)
                val expected = PricingEngine().price(UUID.randomUUID(), sku, Currency.EUR, emptyMap(), annual, asOf)
                assertThat(picked.monthlyAmount).describedAs("$sku as of $asOf").isEqualTo(expected.monthlyAmount)
                assertThat(picked.monthlyAmount).isNotIn(flexible.filter { it.skuId == sku }.map { it.monthlyPrice })
            }
        }
    }

    /** An insert from a release that does not know the column is an annual row, as it always was. */
    @Test
    fun `a row inserted without a plan is annual`() {
        insert("1010020027", 680, "old-release")

        assertThat(prices.listPrices(Currency.EUR, PlanType.ANNUAL_COMMITMENT, wellAfterAnyEffectiveDate)).hasSize(1)
        assertThat(prices.listPrices(Currency.EUR, PlanType.FLEXIBLE, wellAfterAnyEffectiveDate)).isEmpty()
    }

    private fun shippedFile(): String =
        ListPriceSeeder::class.java.classLoader.getResourceAsStream(ListPriceSeeder.RESOURCE)!!.bufferedReader().readText()

    @Test
    fun `the shipped file prices only SKUs that have a published price`() {
        val parsed = ListPriceSeeder.parse(shippedFile())

        // Enterprise is "contact sales" and Frontline publishes no per-seat figure. A row for
        // either could only be a guess, and an UNPRICED seat -- which the product counts and
        // shows as its own category -- is the honest alternative. See the data file's header.
        val unpublished = setOf("1010020026", "1010020020", "1010020030", "1010020031", "1010020034")
        assertThat(parsed.map { it.skuId }).doesNotContainAnyElementsOf(unpublished)
    }

    private companion object {
        const val ANNUAL_SOURCE =
            "workspace.google.com/intl/en_ie/pricing.html:annual-toggle-on:annual-commitment-standard:EUR:2026-10-10"
        const val FLEXIBLE_SOURCE =
            "workspace.google.com/intl/en_ie/pricing.html:annual-toggle-off:flexible-standard:EUR:2026-10-10"
    }
}

package com.licencereclaim.persistence

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * Loads the maintained list-price table (README known gap 1) into `sku_price` at startup.
 *
 * **Why a loader and not a Flyway migration.** A price is data that changes on Google's
 * schedule, not schema that changes on ours. Putting it in a migration would mean a new
 * versioned migration every time Google repriced, and -- because [ListPriceSeeder] runs
 * against a table the test suite truncates after every test -- would make seeded rows appear
 * and vanish depending on test order. A loader that is explicitly invoked is honest about
 * being data.
 *
 * **Idempotent by primary key.** `on conflict do nothing` against
 * `(sku_id, currency, effective_from, source)`, so a restart re-seeds nothing and an operator
 * who has hand-corrected a row keeps their correction. A reprice is a NEW row with a later
 * `effective_from`, never an edit to an existing one: [SkuPriceRepository.listPrices] resolves
 * `effective_from <= asOf`, so keeping history is what lets a scan from last month still
 * explain the figure it showed (Rule 9).
 *
 * **Provenance is the `source` column and it is part of the key.** Every row records the page
 * it came from, the plan it describes and the date it was captured, so any figure on screen
 * can be walked back to a published number. This is what makes
 * [com.licencereclaim.pricing.PriceProvenance.LIST_PRICE_ESTIMATE] an honest tag, not a shrug.
 *
 * **Lives in `persistence`, not `pricing`, and that is not filing.** `pricing` holds a pure
 * decision engine -- no I/O, no Spring -- and `ArchitectureTest` enforces it. This class reads
 * a classpath resource and writes to Postgres: infrastructure that *supplies* the engine,
 * never part of it. It was written into `pricing` first and the guard caught it, which is
 * precisely the invisible trade that test's KDoc warns about.
 *
 * **These prices are estimates and the product says so.** They are Google's standard
 * *annual-commitment* EUR rates (confirmed 2026-10-02; an earlier version of this comment called
 * them flexible-plan rates, which was wrong). A FLEXIBLE tenant pays more per seat, so for that
 * tenant these rows understate cost and saving -- the safe direction, and the product says so
 * (`SavingsLabels.listPriceNote`). The admin override exists for exactly this and takes
 * precedence over anything here. The data file carries the full caveat list; read it before
 * adding a row.
 *
 * **Only annual rows, until the table knows the plan.** `sku_price` has no plan column, and
 * [com.licencereclaim.pricing.PricingEngine] picks a row by date and source whatever the tenant's
 * plan, so a Flexible row would be priced against annual tenants under the annual [SOURCE]. Each
 * CSV row therefore names its plan, and [parse] refuses -- failing startup -- any row that isn't
 * `ANNUAL`. Seeding Flexible rates needs a plan column on `sku_price` first.
 */
@Component
class ListPriceSeeder(
    private val jdbc: JdbcClient,
    @Value("\${licencereclaim.list-prices.seed-on-startup:true}") private val seedOnStartup: Boolean,
) : ApplicationRunner {

    private val log = LoggerFactory.getLogger(ListPriceSeeder::class.java)

    override fun run(args: ApplicationArguments?) {
        if (!seedOnStartup) {
            log.info("list-price seeding disabled (licencereclaim.list-prices.seed-on-startup=false)")
            return
        }
        val inserted = seed()
        log.info("list-price seed complete: {} new row(s) from {}", inserted, RESOURCE)
    }

    /** Returns the number of rows actually inserted -- zero when everything is already present. */
    fun seed(): Int {
        val rows = parse(ClassPathResource(RESOURCE).inputStream.bufferedReader().readText())
        if (rows.isEmpty()) {
            // Not an error: an empty table is the honest state before real prices exist, and
            // the product renders an em dash rather than a fabricated figure for every seat.
            log.warn("no list prices found in {} -- every seat will be UNPRICED", RESOURCE)
            return 0
        }
        return rows.sumOf { row ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from)
                   values (?, ?, ?, ?, ?)
                   on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(row.skuId, row.currency, row.monthlyMinor, row.source, row.effectiveFrom).update()
        }
    }

    internal data class Row(
        val skuId: String,
        val currency: String,
        val monthlyMinor: Long,
        val source: String,
        val effectiveFrom: LocalDate,
    )

    internal companion object {
        const val RESOURCE = "pricing/google-workspace-list-prices.csv"
        const val COLUMNS = "sku_id,sku_name,currency,monthly_minor,effective_from,plan"

        /** The one plan a row may name while `sku_price` has no plan column: what [SOURCE] says. */
        const val ANNUAL = "ANNUAL"

        /**
         * The `source` every seeded row carries. It names the page, the plan and the capture
         * date, because "where did this number come from" must be answerable from the database
         * alone -- not from whoever happens to remember. Changing this string makes every row a
         * NEW row (it is part of the primary key), which is correct: a different provenance is
         * a different price claim, even at the same amount.
         *
         * The date is when the plan column was confirmed (2026-10-02), not the row's
         * `effective_from` (2026-09-23, first capture). Migration V14 relabels rows seeded under
         * [PREVIOUS_SOURCE], which wrongly said "flexible", so a database seeded before this
         * change does not keep a second, mislabelled copy of the same price.
         */
        const val SOURCE = "workspace.google.com/intl/en_ie/pricing.html:annual-commitment-standard:EUR:2026-10-02"

        /** The wrong label the same three rows carried until 2026-10-02. Only V14 and its test use it. */
        const val PREVIOUS_SOURCE = "workspace.google.com/pricing.html:flexible-standard:EUR:2026-09-23"

        internal fun parse(text: String): List<Row> =
            text.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .map { line ->
                    val parts = line.split(",").map(String::trim)
                    require(parts.size == 6) { "malformed list-price row (want $COLUMNS): $line" }
                    require(parts[5] == ANNUAL) {
                        "list-price row is for plan '${parts[5]}', but sku_price has no plan column yet and every " +
                            "seeded row is read as an $ANNUAL (annual-commitment) rate; only $ANNUAL rows can be " +
                            "seeded until sku_price models the plan: $line"
                    }
                    Row(
                        skuId = parts[0],
                        currency = parts[2],
                        monthlyMinor = parts[3].toLong(),
                        source = SOURCE,
                        effectiveFrom = LocalDate.parse(parts[4]),
                    )
                }
                .toList()
    }
}

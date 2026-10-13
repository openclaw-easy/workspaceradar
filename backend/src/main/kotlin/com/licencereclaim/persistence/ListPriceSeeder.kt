package com.licencereclaim.persistence

import com.licencereclaim.pricing.ListPricePlan
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.ApplicationEventPublisher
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
 * **Provenance is the `source` column and it is part of the key.** Every row records, in the
 * CSV itself, the page it came from, the plan it describes and the date it was captured, so any
 * figure on screen can be walked back to a published number. This is what makes
 * [com.licencereclaim.pricing.PriceProvenance.LIST_PRICE_ESTIMATE] an honest tag, not a shrug.
 * [parse] refuses a source that does not name the page, the currency and the row's own plan.
 *
 * **Lives in `persistence`, not `pricing`, and that is not filing.** `pricing` holds a pure
 * decision engine -- no I/O, no Spring -- and `ArchitectureTest` enforces it. This class reads
 * a classpath resource and writes to Postgres: infrastructure that *supplies* the engine,
 * never part of it. It was written into `pricing` first and the guard caught it, which is
 * precisely the invisible trade that test's KDoc warns about.
 *
 * **Two plans, since 2026-10-10.** Each row names its plan, ANNUAL or FLEXIBLE, and is stored
 * with it (`sku_price.plan`, V20). Google's annual-commitment and Flexible rates were both read
 * off the same page, with its Annual toggle on and off; a FLEXIBLE tenant is priced at the
 * Flexible rows and every other tenant at the annual ones ([SkuPriceRepository.listPrices]).
 * The admin override still takes precedence over either. These are still estimates, and the
 * data file carries the full caveat list; read it before adding a row.
 *
 * **Why a Flexible row needs an annual twin that sorts after it.** A release from before V20
 * reads every row whatever its plan and, for a SKU, takes the latest `effective_from`, ties
 * broken by the greatest `source` ([com.licencereclaim.pricing.PricingEngine] and the Settings
 * readers all pick that way). During a rolling deploy or after a rollback, such a release runs
 * against rows this one seeded; if a Flexible row could win that pick, it would price annual
 * tenants at the Flexible rate -- overstating their saving. So [parse] refuses, failing
 * startup, any FLEXIBLE row without an ANNUAL row for the same SKU, currency and
 * `effective_from` whose `source` compares greater. The shipped labels satisfy it by recording
 * the page's toggle state: `annual-toggle-on` sorts after `annual-toggle-off`.
 */
@Component
class ListPriceSeeder(
    private val jdbc: JdbcClient,
    private val events: ApplicationEventPublisher,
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

    /**
     * Returns the number of rows actually inserted -- zero when everything is already present.
     * When any row was new, publishes [ListPricesSeeded] naming the plans those rows are for, so
     * figures already stored can follow ([com.licencereclaim.scan.FlexibleListPriceRollout]).
     */
    fun seed(): Int {
        val rows = parse(ClassPathResource(RESOURCE).inputStream.bufferedReader().readText())
        if (rows.isEmpty()) {
            // Not an error: an empty table is the honest state before real prices exist, and
            // the product renders an em dash rather than a fabricated figure for every seat.
            log.warn("no list prices found in {} -- every seat will be UNPRICED", RESOURCE)
            return 0
        }
        val inserted = rows.filter { row ->
            jdbc.sql(
                """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from, plan)
                   values (?, ?, ?, ?, ?, ?)
                   on conflict (sku_id, currency, effective_from, source) do nothing""",
            ).params(row.skuId, row.currency, row.monthlyMinor, row.source, row.effectiveFrom, row.plan.name).update() > 0
        }
        if (inserted.isNotEmpty()) events.publishEvent(ListPricesSeeded(inserted.map { it.plan }.toSet()))
        return inserted.size
    }

    internal data class Row(
        val skuId: String,
        val skuName: String,
        val currency: String,
        val monthlyMinor: Long,
        val source: String,
        val effectiveFrom: LocalDate,
        val plan: ListPricePlan,
    )

    internal companion object {
        const val RESOURCE = "pricing/google-workspace-list-prices.csv"
        const val COLUMNS = "sku_id,sku_name,currency,monthly_minor,effective_from,plan,source"

        /** Every source names the page it was read from. */
        private const val PAGE = "workspace.google.com/"

        /**
         * The label of the three annual rows first captured 2026-09-23 and confirmed as the
         * annual column on 2026-10-02. It is part of the primary key, so the shipped file must
         * keep it byte for byte: a different string would be a second copy of the same price.
         * Migration V14 relabelled rows seeded under [PREVIOUS_SOURCE], which wrongly said
         * "flexible".
         */
        const val SOURCE = "workspace.google.com/intl/en_ie/pricing.html:annual-commitment-standard:EUR:2026-10-02"

        /** The wrong label the same three rows carried until 2026-10-02. Only V14 and its test use it. */
        const val PREVIOUS_SOURCE = "workspace.google.com/pricing.html:flexible-standard:EUR:2026-09-23"

        internal fun parse(text: String): List<Row> {
            val rows = text.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .map { line ->
                    val parts = line.split(",").map(String::trim)
                    require(parts.size == 7) { "malformed list-price row (want $COLUMNS): $line" }
                    val plan = ListPricePlan.entries.firstOrNull { it.name == parts[5] }
                    requireNotNull(plan) {
                        "list-price row names plan '${parts[5]}'; a plan is one of ${ListPricePlan.entries}: $line"
                    }
                    val source = parts[6]
                    require(source.startsWith(PAGE) && source.contains(":${parts[2]}:") && namesOnly(source, plan)) {
                        "list-price row's source must name the $PAGE page it was read from, its currency " +
                            "(:${parts[2]}:) and its own plan ($plan), and not the other plan: $line"
                    }
                    Row(
                        skuId = parts[0],
                        skuName = parts[1],
                        currency = parts[2],
                        monthlyMinor = parts[3].toLong(),
                        source = source,
                        effectiveFrom = LocalDate.parse(parts[4]),
                        plan = plan,
                    )
                }
                .toList()
            requireOldReleasesPickAnnual(rows)
            return rows
        }

        private fun namesOnly(source: String, plan: ListPricePlan): Boolean = when (plan) {
            ListPricePlan.ANNUAL -> source.contains("annual-commitment") && !source.contains("flexible")
            ListPricePlan.FLEXIBLE -> source.contains("flexible") && !source.contains("annual-commitment")
        }

        /** See the class KDoc: a release from before V20 must still land on an annual row. */
        private fun requireOldReleasesPickAnnual(rows: List<Row>) {
            rows.filter { it.plan == ListPricePlan.FLEXIBLE }.forEach { flexible ->
                require(
                    rows.any {
                        it.plan == ListPricePlan.ANNUAL && it.skuId == flexible.skuId && it.currency == flexible.currency &&
                            it.effectiveFrom == flexible.effectiveFrom && it.source > flexible.source
                    },
                ) {
                    "FLEXIBLE list-price row for ${flexible.skuId} ${flexible.currency} from ${flexible.effectiveFrom} " +
                        "has no ANNUAL row with the same SKU, currency and effective_from whose source sorts after " +
                        "'${flexible.source}'; a release from before V20 would price annual tenants at it"
                }
            }
        }
    }
}

/** Published by [ListPriceSeeder.seed] when it inserted rows; [plans] are the plans of those rows. */
data class ListPricesSeeded(val plans: Set<ListPricePlan>)

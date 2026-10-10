package com.licencereclaim.scan

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.persistence.ListPriceSeeder
import com.licencereclaim.persistence.ListPricesSeeded
import com.licencereclaim.pricing.ListPricePlan
import com.licencereclaim.savings.PlanType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * A tenant that declared FLEXIBLE before this release was scanned at the annual rate (the only
 * one there was). When the seeder first inserts the Flexible rows, its kept scans are repriced at
 * them -- otherwise every screen would say "Flexible-plan list price" over annual figures until
 * its next scan. Nobody else is touched.
 */
class FlexibleListPriceRolloutTest(
    @Autowired val seeder: ListPriceSeeder,
    @Autowired val rollout: FlexibleListPriceRollout,
) : ApiTestBase() {

    /** FixtureDomain's Business Standard seats hold SKU 1010020027, the real Business Starter id. */
    private val sku = "1010020027"

    private fun lines(jobId: UUID): Set<Pair<Long?, String>> =
        jdbc.sql("select monthly_amount_minor, price_provenance from savings_line where scan_job_id = ? and sku_id = ?")
            .params(jobId, sku)
            .query { rs, _ -> (rs.getObject("monthly_amount_minor") as Number?)?.toLong() to rs.getString("price_provenance") }
            .set()

    @Test
    fun `seeding the Flexible rows reprices the kept scans of Flexible tenants, and only theirs`() {
        val (flexible, flexibleJob) = runFixtureScan("rollout-flexible")
        val (annual, annualJob) = runFixtureScan("rollout-annual")
        // Declared before this release: written straight to the tenant, as the old release did,
        // with no repricing.
        tenants.updatePlan(flexible, PlanType.FLEXIBLE, null)
        tenants.updatePlan(annual, PlanType.ANNUAL_COMMITMENT, null)
        assertThat(lines(flexibleJob)).containsExactly(1380L to "LIST_PRICE_ESTIMATE")

        assertThat(seeder.seed()).isGreaterThan(0)

        // 8.10: Google's Flexible Business Starter rate, the latest Flexible row for this SKU.
        assertThat(lines(flexibleJob)).containsExactly(810L to "LIST_PRICE_ESTIMATE")
        assertThat(lines(annualJob)).describedAs("an annual tenant is not repriced").containsExactly(1380L to "LIST_PRICE_ESTIMATE")
    }

    @Test
    fun `new annual rows alone reprice nobody`() {
        val (flexible, jobId) = runFixtureScan("rollout-annual-only")
        tenants.updatePlan(flexible, PlanType.FLEXIBLE, null)
        jdbc.sql(
            """insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from, plan)
               values (?, 'EUR', 999, 'fixture-flexible', date '2025-01-01', 'FLEXIBLE')""",
        ).params(sku).update()

        rollout.on(ListPricesSeeded(setOf(ListPricePlan.ANNUAL)))

        assertThat(lines(jobId)).containsExactly(1380L to "LIST_PRICE_ESTIMATE")
    }
}

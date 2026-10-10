package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.insight.BriefInputsLoader
import com.licencereclaim.scan.ScanOrchestrator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Never-used licences (AI insights spec §2.3). The fixture's `ent-new-*` seats were created 10
 * days before the scan and appear in no usage report, so the grace period counts them as
 * ACTIVE: exactly the case this exists for.
 */
class NeverUsedTest(
    @Autowired val tenants: TenantRepository,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val results: ScanResultRepository,
    @Autowired val jdbc: JdbcClient,
    @Autowired val loader: BriefInputsLoader,
) : PostgresTestBase() {

    private fun scan(tenantId: UUID, daysAgo: Long): UUID {
        val job = orchestrator.runNow(tenantId, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        jobs.backdateStartedAt(job.id, Instant.now().minus(Duration.ofDays(daysAgo)))
        return job.id
    }

    private fun newHires(tenantId: UUID): Set<UUID> =
        jdbc.sql("select id from seat where tenant_id = ? and primary_email like 'ent-new-%'")
            .param(tenantId).query(UUID::class.java).set()

    @Test
    fun `a licence first seen 31 days ago on a seat with no activity at all is never-used`() {
        val tenant = tenants.create("C-never-31", "never-31.test").id
        scan(tenant, daysAgo = 31)
        val latest = scan(tenant, daysAgo = 0)
        val hires = newHires(tenant)
        assertThat(hires).describedAs("guard: fixture new hires").hasSize(3)
        assertThat(results.neverUsedSeatIds(tenant, latest)).containsExactlyInAnyOrderElementsOf(hires)
    }

    @Test
    fun `first seen 29 days ago is not flagged yet`() {
        val tenant = tenants.create("C-never-29", "never-29.test").id
        scan(tenant, daysAgo = 29)
        val latest = scan(tenant, daysAgo = 0)
        assertThat(results.neverUsedSeatIds(tenant, latest)).isEmpty()
    }

    /** The rule is "at least 30 days": first seen exactly 30 days before this scan started counts,
     *  a second later does not. Both start times are pinned, so the clock cannot drift between them. */
    @Test
    fun `first seen exactly 30 days before this scan is flagged, a second less is not`() {
        val tenant = tenants.create("C-never-30", "never-30.test").id
        val first = scan(tenant, daysAgo = 0)
        val latest = scan(tenant, daysAgo = 0)
        val latestStart = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
        jobs.backdateStartedAt(latest, latestStart)
        jobs.backdateStartedAt(first, latestStart.minus(Duration.ofDays(30)))
        assertThat(results.neverUsedSeatIds(tenant, latest)).containsExactlyInAnyOrderElementsOf(newHires(tenant)).hasSize(3)

        jobs.backdateStartedAt(first, latestStart.minus(Duration.ofDays(30)).plusSeconds(1))
        assertThat(results.neverUsedSeatIds(tenant, latest)).isEmpty()
    }

    @Test
    fun `any recorded activity clears the flag, and so does suspension`() {
        val tenant = tenants.create("C-never-act", "never-act.test").id
        scan(tenant, daysAgo = 31)
        val latest = scan(tenant, daysAgo = 0)
        val (used, suspended) = newHires(tenant).sorted().take(2)
        jdbc.sql("update dormancy_verdict set last_activity_at = now() where scan_job_id = ? and seat_id = ?").params(latest, used).update()
        jdbc.sql("update dormancy_verdict set suspended = true where scan_job_id = ? and seat_id = ?").params(latest, suspended).update()
        assertThat(results.neverUsedSeatIds(tenant, latest)).doesNotContain(used, suspended).hasSize(1)
    }

    /** 2026-10-10 audit: mail arriving in a mailbox is not its owner using the licence. */
    @Test
    fun `received mail alone does not clear the flag, any real activity row does`() {
        val tenant = tenants.create("C-never-recv", "never-recv.test").id
        scan(tenant, daysAgo = 31)
        val latest = scan(tenant, daysAgo = 0)
        val (receivesOnly, sends) = newHires(tenant).sorted().take(2)
        fun activity(seat: UUID, key: String) = jdbc.sql(
            """insert into seat_activity (id, tenant_id, scan_job_id, seat_id, signal_key, report_date, last_active_at)
               values (?, ?, ?, ?, ?, current_date, now())""",
        ).params(UUID.randomUUID(), tenant, latest, seat, key).update()
        activity(receivesOnly, "gmail:num_emails_received")
        activity(sends, "gmail:num_emails_sent")
        assertThat(results.neverUsedSeatIds(tenant, latest)).contains(receivesOnly).doesNotContain(sends)
    }

    @Test
    fun `dormant seats are never double-counted as never-used`() {
        val tenant = tenants.create("C-never-dormant", "never-dormant.test").id
        scan(tenant, daysAgo = 31)
        val latest = scan(tenant, daysAgo = 0)
        val dormant = jdbc.sql("select seat_id from dormancy_verdict where scan_job_id = ? and state = 'DORMANT'")
            .param(latest).query(UUID::class.java).set()
        assertThat(results.neverUsedSeatIds(tenant, latest)).doesNotContainAnyElementsOf(dormant)
    }

    /** Spec §2.3 flags (seat, SKU) pairs: a licence added on this scan is still in its grace
     *  period, so it is not "never used" merely because it sits on a seat that is. */
    @Test
    fun `a seat with an old and a just-added licence is counted once and priced for the old licence only`() {
        val tenant = tenants.create("C-never-mixed", "never-mixed.test").id
        FixtureDomain.listPrices.forEach { price ->
            jdbc.sql("insert into sku_price (sku_id, currency, monthly_list_price_minor, source, effective_from) values (?, ?, ?, ?, ?)")
                .params(price.skuId, price.monthlyPrice.currency.name, price.monthlyPrice.minorUnits, price.source, price.effectiveFrom).update()
        }
        scan(tenant, daysAgo = 31)
        val latest = scan(tenant, daysAgo = 0)
        val seat = newHires(tenant).sorted().first()
        val oldSku = jdbc.sql("select sku_id from seat_licence where scan_job_id = ? and seat_id = ?")
            .params(latest, seat).query(String::class.java).single()
        val newSku = FixtureDomain.listPrices.map { it.skuId }.first { it != oldSku }
        jdbc.sql(
            """insert into seat_licence (id, tenant_id, scan_job_id, seat_id, product_id, sku_id, sku_name)
               values (?, ?, ?, ?, 'Google-Apps', ?, 'Added this month')""",
        ).params(UUID.randomUUID(), tenant, latest, seat, newSku).update()

        assertThat(results.neverUsedSeatIds(tenant, latest)).contains(seat).hasSize(3)
        assertThat(results.neverUsedSeatSkus(tenant, latest)[seat]).containsExactly(oldSku)
        val inputs = loader.load(tenants.find(tenant)!!, jobs.find(tenant, latest)!!)
        assertThat(inputs.neverUsed).hasSize(3)
        val seatLicences = inputs.neverUsed.single { licences -> licences.any { it.seatId == seat } }
        assertThat(seatLicences.map { it.skuId }).containsExactly(oldSku)
    }
}

package com.licencereclaim.persistence

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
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

    @Test
    fun `dormant seats are never double-counted as never-used`() {
        val tenant = tenants.create("C-never-dormant", "never-dormant.test").id
        scan(tenant, daysAgo = 31)
        val latest = scan(tenant, daysAgo = 0)
        val dormant = jdbc.sql("select seat_id from dormancy_verdict where scan_job_id = ? and state = 'DORMANT'")
            .param(latest).query(UUID::class.java).set()
        assertThat(results.neverUsedSeatIds(tenant, latest)).doesNotContainAnyElementsOf(dormant)
    }
}

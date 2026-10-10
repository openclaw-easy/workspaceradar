package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Weekly rescans are paid (spec §4.3): free tenants are skipped, before the per-sweep cap. */
class MonitoringBillingTest : PostgresTestBase() {

    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var jobs: ScanJobRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var orchestrator: ScanOrchestrator

    private val now = Instant.now()

    private fun connected(tag: String, daysAgo: Long): UUID {
        val tenant = tenants.create("C-monbill-$tag", "monbill-$tag.test")
        credentials.save(tenant.id, "admin@monbill-$tag.test", "refresh-$tag", listOf("scope"))
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        jobs.backdateStartedAt(job.id, now.minus(Duration.ofDays(daysAgo)))
        tenants.markAdminSeen(tenant.id)
        return tenant.id
    }

    private fun scheduler(paid: Set<UUID>, maxPerSweep: Int) = MonitoringScheduler(
        tenants, jobs, orchestrator, MonitoringClientFactory { { FixtureDomain.client } },
        Duration.ofDays(7), Duration.ofHours(6), maxPerSweep, Duration.ofDays(90),
        Entitlement { it.id in paid },
    )

    private fun awaitTerminal(tenantId: UUID) {
        val deadline = System.currentTimeMillis() + 20_000
        while (jobs.inFlight(tenantId) != null && System.currentTimeMillis() < deadline) Thread.sleep(50)
    }

    @Test
    fun `a free tenant waiting longer never takes a paid tenant's place in the sweep`() {
        val free = connected("free", daysAgo = 10)
        val paid = connected("paid", daysAgo = 8)

        val started = scheduler(paid = setOf(paid), maxPerSweep = 1).runDue(now, FixtureDomain.TODAY)

        assertThat(started).containsExactly(paid)
        awaitTerminal(paid)
        assertThat(jobs.recent(free, 10).map { it.status }).hasSize(1).allMatch { it == ScanStatus.COMPLETE || it == ScanStatus.PARTIAL }
    }

    @Test
    fun `with billing absent everyone is rescanned as before`() {
        val a = connected("a", daysAgo = 9)
        val b = connected("b", daysAgo = 8)
        val started = MonitoringScheduler(
            tenants, jobs, orchestrator, MonitoringClientFactory { { FixtureDomain.client } },
            Duration.ofDays(7), Duration.ofHours(6), 10, Duration.ofDays(90),
        ).runDue(now, FixtureDomain.TODAY)
        assertThat(started).containsExactlyInAnyOrder(a, b)
        awaitTerminal(a); awaitTerminal(b)
    }

    @Test
    fun `an entitlement check that throws skips only that tenant`() {
        val broken = connected("broken", daysAgo = 10)
        val paid = connected("okpaid", daysAgo = 9)
        val sweep = MonitoringScheduler(
            tenants, jobs, orchestrator, MonitoringClientFactory { { FixtureDomain.client } },
            Duration.ofDays(7), Duration.ofHours(6), 10, Duration.ofDays(90),
            Entitlement { if (it.id == broken) error("billing down") else it.id == paid },
        )
        assertThat(sweep.runDue(now, FixtureDomain.TODAY)).containsExactly(paid)
        awaitTerminal(paid)
    }
}

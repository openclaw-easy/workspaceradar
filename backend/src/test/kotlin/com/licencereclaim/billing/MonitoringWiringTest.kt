package com.licencereclaim.billing

import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.scan.MonitoringScheduler
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Production wiring: with billing on, Spring hands the real scheduler BillingService, not EVERYONE. */
class MonitoringWiringTest : BillingTestBase() {

    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var scheduler: MonitoringScheduler

    private fun due(tag: String): Pair<UUID, String> {
        val tenant = tenants.create("C-wire-$tag", "wire-$tag.test")
        credentials.save(tenant.id, "admin@wire-$tag.test", "refresh-$tag", listOf("scope"))
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        jobs.backdateStartedAt(job.id, Instant.now().minus(Duration.ofDays(10)))
        tenants.markAdminSeen(tenant.id)
        return tenant.id to tenant.googleCustomerId
    }

    @Test
    fun `the injected scheduler rescans a subscribed domain and skips a free one`() {
        val (free, _) = due("free")
        val (paid, paidCustomer) = due("paid")
        subscribe(paidCustomer)

        val started = scheduler.runDue(Instant.now(), FixtureDomain.TODAY)

        assertThat(started).contains(paid).doesNotContain(free)
        val deadline = System.currentTimeMillis() + 20_000
        while (jobs.inFlight(paid) != null && System.currentTimeMillis() < deadline) Thread.sleep(50)
    }
}

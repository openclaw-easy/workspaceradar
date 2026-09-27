package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The weekly monitoring sweep (docs/FEATURES.md, Batch 4 feature 2). Built by hand around the
 * real orchestrator and repositories, with a client factory that scans the fixture domain
 * instead of Google.
 */
class MonitoringSchedulerTest : PostgresTestBase() {

    @Autowired lateinit var tenants: TenantRepository
    @Autowired lateinit var jobs: ScanJobRepository
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var orchestrator: ScanOrchestrator

    private val now = Instant.now()
    private val today = FixtureDomain.TODAY

    private fun scheduler(
        factory: MonitoringClientFactory = MonitoringClientFactory { { FixtureDomain.client } },
        maxPerSweep: Int = 50,
    ) = MonitoringScheduler(tenants, jobs, orchestrator, factory, Duration.ofDays(7), Duration.ofHours(6), maxPerSweep, Duration.ofDays(90))

    /** A connected tenant whose latest scan FAILED with [errorCode], [hoursAgo] hours ago. */
    private fun failed(tag: String, errorCode: String, hoursAgo: Long): UUID {
        val tenant = connected(tag, daysAgo = 8)
        jobs.create(tenant, FixtureDomain.THRESHOLD_DAYS).also {
            jobs.markFailed(tenant, it.id, errorCode, null)
            jobs.backdateStartedAt(it.id, now.minus(Duration.ofHours(hoursAgo)))
        }
        return tenant
    }

    /** A connected tenant whose last scan finished [daysAgo] days ago with [threshold]. */
    private fun connected(tag: String, daysAgo: Long, threshold: Int = FixtureDomain.THRESHOLD_DAYS): UUID {
        val tenant = tenants.create("C-mon-$tag", "mon-$tag.test")
        credentials.save(tenant.id, "admin@mon-$tag.test", "refresh-$tag", listOf("scope"))
        val job = orchestrator.runNow(tenant.id, threshold, FixtureDomain.client, today)
        jobs.backdateStartedAt(job.id, now.minus(Duration.ofDays(daysAgo)))
        return tenant.id
    }

    private fun awaitTerminal(tenantId: UUID) {
        val deadline = System.currentTimeMillis() + 20_000
        while (jobs.inFlight(tenantId) != null && System.currentTimeMillis() < deadline) Thread.sleep(50)
    }

    /** Retention (docs/decisions/2026-09-27-scan-history-retention.md): a weekly scan nobody
     *  looks at gives the customer nothing, and it's the product reading a directory unprompted.
     *  The admin's own monitoring setting is left alone, so it resumes as soon as they return. */
    @Test
    fun `a tenant no admin has opened for 90 days is not rescanned, and is again once one comes back`() {
        val idle = connected("idle", daysAgo = 8)
        tenants.backdateAdminSeen(idle, now.minus(Duration.ofDays(91)))
        val active = connected("active", daysAgo = 8)
        tenants.backdateAdminSeen(active, now.minus(Duration.ofDays(89)))

        assertThat(scheduler().runDue(now, today)).containsExactly(active)
        awaitTerminal(active)
        assertThat(tenants.find(idle)!!.monitoringEnabled).isTrue()

        tenants.markAdminSeen(idle)
        assertThat(scheduler().runDue(now, today)).containsExactly(idle)
        awaitTerminal(idle)
    }

    @Test
    fun `a connected tenant last scanned over a week ago is rescanned, as SCHEDULED, with its own threshold`() {
        FixtureDomain.listPrices.size // touch the fixture before timing starts
        val due = connected("due", daysAgo = 8, threshold = 60)

        val started = scheduler().runDue(now, today)

        assertThat(started).containsExactly(due)
        awaitTerminal(due)
        val latest = jobs.latest(due)!!
        assertThat(latest.trigger).isEqualTo(ScanTrigger.SCHEDULED)
        assertThat(latest.thresholdDays).isEqualTo(60)
        assertThat(latest.status).isEqualTo(ScanStatus.COMPLETE)
    }

    @Test
    fun `nobody else is due -- recent, switched off, never scanned, no credential, or already scanning`() {
        connected("recent", daysAgo = 3)
        val off = connected("off", daysAgo = 8).also { tenants.setMonitoring(it, false) }
        tenants.create("C-mon-never", "mon-never.test").also {
            credentials.save(it.id, "admin@mon-never.test", "refresh-never", listOf("scope"))
        }
        val noCredential = tenants.create("C-mon-nocred", "mon-nocred.test")
        orchestrator.runNow(noCredential.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, today)
            .also { jobs.backdateStartedAt(it.id, now.minus(Duration.ofDays(8))) }
        val busy = connected("busy", daysAgo = 8)
        jobs.create(busy, FixtureDomain.THRESHOLD_DAYS).also { jobs.backdateStartedAt(it.id, now.minus(Duration.ofDays(8))) }

        // Guard the guard: the same sweep does pick up a tenant that is due.
        val due = connected("control", daysAgo = 8)

        assertThat(scheduler().runDue(now, today)).containsExactly(due)
        awaitTerminal(due)
        assertThat(jobs.recent(off, 10)).hasSize(1)
        assertThat(jobs.recent(busy, 10)).hasSize(2)
    }

    @Test
    fun `a scan refused by our Google credential waits the full week -- a revoked grant must not be retried hourly`() {
        failed("revoked", "AUTH_FAILED", hoursAgo = 7)
        assertThat(scheduler().runDue(now, today)).isEmpty()
    }

    /** D3 (2026-09-27): a failure that has nothing to do with the grant retries within hours. */
    @Test
    fun `a transient failure is retried after six hours, not a week`() {
        val rejected = failed("rejected", "SCAN_REJECTED", hoursAgo = 7)
        val errored = failed("errored", "SCAN_ERROR", hoursAgo = 7)
        val abandoned = failed("abandoned", "SCAN_ABANDONED", hoursAgo = 7)
        failed("too-soon", "SCAN_ERROR", hoursAgo = 2)

        val started = scheduler().runDue(now, today)
        assertThat(started).containsExactlyInAnyOrder(rejected, errored, abandoned)
        started.forEach(::awaitTerminal)
    }

    /** B12: a sweep used to queue every due tenant at once; past ~54 the pool rejected them. */
    @Test
    fun `one sweep starts at most its cap, the longest-waiting tenants first`() {
        val oldest = connected("cap-oldest", daysAgo = 12)
        val older = connected("cap-older", daysAgo = 10)
        connected("cap-old", daysAgo = 8)

        val started = scheduler(maxPerSweep = 2).runDue(now, today)

        assertThat(started).containsExactly(oldest, older)
        started.forEach(::awaitTerminal)
    }

    @Test
    fun `a scheduled scan runs on its own executor, never on the one admins' scans wait for`() {
        val tenant = connected("own-pool", daysAgo = 8)
        var thread: String? = null
        val factory = MonitoringClientFactory {
            { _ ->
                object : com.licencereclaim.google.GoogleWorkspaceClient by FixtureDomain.client {
                    override fun listUsers() = FixtureDomain.client.listUsers().also { thread = Thread.currentThread().name }
                }
            }
        }

        scheduler(factory).runDue(now, today)
        awaitTerminal(tenant)

        assertThat(thread).startsWith("monitor-scan-")
    }

    @Test
    fun `one tenant failing to start does not stop the sweep for the others`() {
        val bad = connected("bad", daysAgo = 8)
        val good = connected("good", daysAgo = 9)
        val factory = MonitoringClientFactory { t ->
            if (t.id == bad) error("simulated token failure") else { _ -> FixtureDomain.client }
        }

        assertThat(scheduler(factory).runDue(now, today)).containsExactly(good)
        awaitTerminal(good)
    }

    @Test
    fun `two simultaneous starts for one tenant create exactly one scan`() {
        val tenant = tenants.create("C-mon-race", "mon-race.test")
        val pool = Executors.newFixedThreadPool(8)
        val gate = CountDownLatch(1)
        val results = (1..8).map {
            pool.submit<Boolean> {
                gate.await()
                jobs.createIfIdle(tenant.id, FixtureDomain.THRESHOLD_DAYS, ScanTrigger.SCHEDULED) != null
            }
        }
        gate.countDown()
        val created = results.count { it.get(20, TimeUnit.SECONDS) }
        pool.shutdown()

        assertThat(created).isEqualTo(1)
        assertThat(jobs.recent(tenant.id, 10)).hasSize(1)
    }
}

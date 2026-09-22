package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant

/**
 * Item 9 of the batch-2 fix wave: every failure path *inside*
 * [ScanOrchestrator.runPipeline] is guarded, but a JVM restart, a deploy, or a hung call
 * strands a job at [ScanStatus.QUEUED]/[ScanStatus.ROSTER_READY] forever -- nothing inside
 * `runPipeline` ever runs to catch that, because `runPipeline` itself never runs again. This
 * test invokes [StaleJobReaper.reapStaleJobs] directly, the method Spring's scheduler calls.
 */
class StaleJobReaperTest(
    @Autowired val reaper: StaleJobReaper,
    @Autowired val jobs: ScanJobRepository,
    @Autowired val results: ScanResultRepository,
    @Autowired val tenants: TenantRepository,
) : PostgresTestBase() {

    @Test
    fun `a QUEUED job older than the staleness threshold is marked FAILED with SCAN_ABANDONED`() {
        val tenant = tenants.create("C-stale-queued", "stale-queued.test")
        val job = jobs.create(tenant.id, 90)
        jobs.backdateStartedAt(job.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))

        reaper.reapStaleJobs()

        val reaped = jobs.find(tenant.id, job.id)!!
        assertThat(reaped.status).isEqualTo(ScanStatus.FAILED)
        assertThat(reaped.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
    }

    @Test
    fun `a ROSTER_READY job older than the threshold is reaped too, and its result rows are cleared`() {
        val tenant = tenants.create("C-stale-roster", "stale-roster.test")
        val job = jobs.create(tenant.id, 90)
        jobs.markRosterReady(tenant.id, job.id, seatCount = 1, committedMonthlyMinor = 0L, unpricedSeatCount = 0)
        jobs.backdateStartedAt(job.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))

        reaper.reapStaleJobs()

        val reaped = jobs.find(tenant.id, job.id)!!
        assertThat(reaped.status).isEqualTo(ScanStatus.FAILED)
        assertThat(reaped.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
        assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
    }

    @Test
    fun `a job within the staleness threshold is left alone`() {
        val tenant = tenants.create("C-stale-fresh", "stale-fresh.test")
        val job = jobs.create(tenant.id, 90)

        reaper.reapStaleJobs()

        val untouched = jobs.find(tenant.id, job.id)!!
        assertThat(untouched.status).isEqualTo(ScanStatus.QUEUED)
        assertThat(untouched.errorCode).isNull()
    }

    @Test
    fun `a job already in a terminal status is never touched, even if old`() {
        val tenant = tenants.create("C-stale-terminal", "stale-terminal.test")
        val job = jobs.create(tenant.id, 90)
        jobs.markFinished(tenant.id, job.id, ScanStatus.COMPLETE, null)
        jobs.backdateStartedAt(job.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))

        reaper.reapStaleJobs()

        val untouched = jobs.find(tenant.id, job.id)!!
        assertThat(untouched.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(untouched.errorCode).isNull()
    }
}

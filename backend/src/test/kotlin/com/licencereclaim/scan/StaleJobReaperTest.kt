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
import java.time.LocalDate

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

    /**
     * Fix-wave regression 2, the exact race described: a genuinely stuck job gets reaped to
     * `FAILED`/`SCAN_ABANDONED` -- entirely correctly, it really had been stuck. But the
     * pipeline that produced it does not know that happened, and a moment later tries to
     * finish it normally via [ScanJobRepository.markFinished]. Before this fix, that UPDATE
     * was unconditional on status and would silently resurrect the row to `COMPLETE`, with the
     * verdicts/savings lines the reaper had already deleted never rewritten -- a `COMPLETE`
     * job serving `{minorUnits: 0}`. [ScanJobRepository.markFinished] must now ignore a
     * transition attempt on a row that has already left `QUEUED`/`ROSTER_READY`, leaving the
     * reaper's FAILED verdict as the one that sticks.
     */
    @Test
    fun `a job the reaper already failed cannot be resurrected by a late markFinished call from the live pipeline`() {
        val tenant = tenants.create("C-race-mark-finished", "race-mark-finished.test")
        val job = jobs.create(tenant.id, 90)
        jobs.backdateStartedAt(job.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))

        reaper.reapStaleJobs()
        val reaped = jobs.find(tenant.id, job.id)!!
        assertThat(reaped.status).isEqualTo(ScanStatus.FAILED)

        // The live pipeline, unaware it was already reaped, finally finishes and tries to
        // mark the same job COMPLETE. This must be silently ignored -- not throw (that would
        // just relocate the same bug to an uncaught exception on a background thread), and
        // absolutely not resurrect the row.
        jobs.markFinished(tenant.id, job.id, ScanStatus.COMPLETE, LocalDate.of(2026, 9, 16))

        val stillFailed = jobs.find(tenant.id, job.id)!!
        assertThat(stillFailed.status).isEqualTo(ScanStatus.FAILED)
        assertThat(stillFailed.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
        assertThat(stillFailed.usageSnapshotDate).isNull()
        assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
    }

    /** Same race, the other direction: [ScanJobRepository.markFailed] -- what
     *  [StaleJobReaper] itself calls -- must not flip a job the live pipeline finished
     *  correctly (in the tiny window between [ScanJobRepository.staleJobs] listing it and the
     *  reaper acting on it) from `COMPLETE` to `FAILED`. That would be strictly worse than the
     *  regression this fix exists for: destroying a correct, already-persisted result instead
     *  of merely failing to protect one. */
    @Test
    fun `markFailed cannot flip a job that finished correctly in the same race window`() {
        val tenant = tenants.create("C-race-mark-failed", "race-mark-failed.test")
        val job = jobs.create(tenant.id, 90)
        jobs.markFinished(tenant.id, job.id, ScanStatus.COMPLETE, LocalDate.of(2026, 9, 16))

        jobs.markFailed(tenant.id, job.id, StaleJobReaper.ERROR_CODE, "should never apply")

        val stillComplete = jobs.find(tenant.id, job.id)!!
        assertThat(stillComplete.status).isEqualTo(ScanStatus.COMPLETE)
        assertThat(stillComplete.errorCode).isNull()
    }

    /** Same protection one stage earlier: [ScanJobRepository.markRosterReady] must not
     *  resurrect a job the reaper already failed while `RosterStage` was still in flight. */
    @Test
    fun `a job the reaper already failed cannot be resurrected by a late markRosterReady call`() {
        val tenant = tenants.create("C-race-mark-roster", "race-mark-roster.test")
        val job = jobs.create(tenant.id, 90)
        jobs.backdateStartedAt(job.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))

        reaper.reapStaleJobs()
        assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.FAILED)

        jobs.markRosterReady(tenant.id, job.id, seatCount = 5, committedMonthlyMinor = 1000L, unpricedSeatCount = 0)

        val stillFailed = jobs.find(tenant.id, job.id)!!
        assertThat(stillFailed.status).isEqualTo(ScanStatus.FAILED)
        assertThat(stillFailed.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
    }
}

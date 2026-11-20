package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.UsageReport
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.reset
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.mock.mockito.SpyBean
import org.springframework.jdbc.core.simple.JdbcClient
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
    @Autowired val env: org.springframework.core.env.Environment,
    @Autowired val tenants: TenantRepository,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val failures: ScanFailureWriter,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    // @SpyBean rather than @Autowired -- these two need to be forced to throw for the
    // "the sweep survives its own cleanup failing" tests below, the same technique
    // DormancyStageAtomicityTest uses. Every other test in this class uses them completely
    // normally; a spy with nothing stubbed just delegates to the real, Postgres-backed bean.
    @SpyBean
    lateinit var jobs: ScanJobRepository

    @SpyBean
    lateinit var results: ScanResultRepository

    /**
     * Ruling 489: the sweep's interval is a property, five minutes unless set, and a day in the suite: a cached context's own
     * sweep would otherwise fail a job a test backdated (MonitoringSchedulerTest's "busy" tenant) beside the test.
     */
    @Test
    fun `the sweep's interval is a property, five minutes by default and a day in the test suite`() {
        val schedule = StaleJobReaper::class.java.getMethod("reapStaleJobs").getAnnotation(org.springframework.scheduling.annotation.Scheduled::class.java)
        assertThat(schedule.fixedDelayString).isEqualTo("\${licencereclaim.stale-job-sweep-interval-ms:300000}")
        assertThat(schedule.initialDelayString).isEqualTo(schedule.fixedDelayString)
        assertThat(env.resolvePlaceholders(schedule.fixedDelayString)).isEqualTo("86400000")
    }

    @Test
    fun `a QUEUED job older than the staleness threshold is marked FAILED with SCAN_ABANDONED`() {
        val tenant = tenants.create("C-stale-queued", "stale-queued.test")
        val job = jobs.create(tenant.id, 90)
        // Picked up by a thread, then stuck: a job still waiting in a queue has its own, longer
        // bound (audit 2026-10-10, finding 1; QueuedScanTest).
        jobs.markPickedUp(tenant.id, job.id)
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
        // Picked up by a thread, then stuck: a job still waiting in a queue has its own, longer
        // bound (audit 2026-10-10, finding 1; QueuedScanTest).
        jobs.markPickedUp(tenant.id, job.id)
        jobs.backdateStartedAt(job.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))

        reaper.reapStaleJobs()

        val reaped = jobs.find(tenant.id, job.id)!!
        assertThat(reaped.status).isEqualTo(ScanStatus.FAILED)
        assertThat(reaped.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
        assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
    }

    /**
     * Staleness is time since the last progress, not since creation. A scan that waited in the
     * executor queue, or whose early stages were slow, is still alive if it recently moved on --
     * reaping it would delete a correct result because a later stage was slow.
     */
    @Test
    fun `a job that started long ago but made progress recently is left alone`() {
        val tenant = tenants.create("C-stale-progress", "stale-progress.test")
        val job = jobs.create(tenant.id, 90)
        jdbc.sql("update scan_job set started_at = ? where id = ?")
            .params(java.sql.Timestamp.from(Instant.now().minus(StaleJobReaper.STALE_AFTER.multipliedBy(3))), job.id).update()
        jobs.markRosterReady(tenant.id, job.id, seatCount = 1, committedMonthlyMinor = 0L, unpricedSeatCount = 0)

        reaper.reapStaleJobs()

        assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.ROSTER_READY)
    }

    /**
     * The reaper cannot stop the thread still running a job it reaped. That thread must notice
     * and write nothing: before this, it went on to persist a full set of verdicts and savings
     * lines behind a FAILED job, which the evidence drawer then served as the seat's latest scan.
     */
    @Test
    fun `a pipeline whose job is reaped mid-run writes no results behind the failure`() {
        val tenant = tenants.create("C-stale-midrun", "stale-midrun.test")
        val reapingClient = object : GoogleWorkspaceClient by FixtureDomain.client {
            var reaped = false
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
                if (!reaped) {
                    reaped = true
                    val job = jobs.inFlight(tenant.id)!!
                    failures.failAndClear(tenant.id, job.id, StaleJobReaper.ERROR_CODE, "reaped mid-run by the test")
                }
                return FixtureDomain.client.getUserUsageReport(date, parameters)
            }
        }

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, reapingClient, FixtureDomain.TODAY)

        assertThat(job.status).isEqualTo(ScanStatus.FAILED)
        assertThat(job.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
        assertThat(results.verdicts(tenant.id, job.id)).isEmpty()
        assertThat(
            jdbc.sql("select count(*) from savings_line where scan_job_id = ?").param(job.id).query(Int::class.java).single(),
        ).isZero()
    }

    /**
     * B13: progress used to be stamped only between stages, so one long stage -- many sampled
     * dates, or many Gemini holders on a large domain -- could outlast the staleness threshold
     * and be reaped while it was working. Every Google response recorded now stamps it.
     */
    @Test
    fun `progress is stamped as each Google response is recorded, not only between stages`() {
        val tenant = tenants.create("C-stale-heartbeat", "stale-heartbeat.test")
        val longAgo = java.time.Instant.parse("2026-01-01T00:00:00Z")
        val stamps = mutableListOf<java.time.Instant>()
        fun progress(jobId: java.util.UUID) = jdbc.sql("select last_progress_at from scan_job where id = ?")
            .param(jobId).query(java.sql.Timestamp::class.java).single().toInstant()
        val slowClient = object : GoogleWorkspaceClient by FixtureDomain.client {
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
                val job = jobs.inFlight(tenant.id)!!
                stamps += progress(job.id)
                // As if this stage had been running for months since the last stamp.
                jdbc.sql("update scan_job set last_progress_at = ? where id = ?").params(java.sql.Timestamp.from(longAgo), job.id).update()
                return FixtureDomain.client.getUserUsageReport(date, parameters)
            }
        }

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, slowClient, FixtureDomain.TODAY)

        assertThat(stamps.size).describedAs("several sampled dates in one stage").isGreaterThan(2)
        assertThat(stamps.drop(1)).allSatisfy { assertThat(it).isAfter(longAgo) }
    }

    @Test
    fun `a job reaped in the middle of a stage makes no further Google calls`() {
        val tenant = tenants.create("C-stale-midstage", "stale-midstage.test")
        var callsAfterReap = 0
        val reapingClient = object : GoogleWorkspaceClient by FixtureDomain.client {
            var reaped = false
            override fun getUserUsageReport(date: LocalDate, parameters: List<String>): UsageReport {
                if (reaped) callsAfterReap++
                if (!reaped) {
                    reaped = true
                    val job = jobs.inFlight(tenant.id)!!
                    failures.failAndClear(tenant.id, job.id, StaleJobReaper.ERROR_CODE, "reaped mid-stage by the test")
                }
                return FixtureDomain.client.getUserUsageReport(date, parameters)
            }
        }

        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, reapingClient, FixtureDomain.TODAY)

        assertThat(callsAfterReap).isZero()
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
        // Picked up by a thread, then stuck: a job still waiting in a queue has its own, longer
        // bound (audit 2026-10-10, finding 1; QueuedScanTest).
        jobs.markPickedUp(tenant.id, job.id)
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
        // Picked up by a thread, then stuck: a job still waiting in a queue has its own, longer
        // bound (audit 2026-10-10, finding 1; QueuedScanTest).
        jobs.markPickedUp(tenant.id, job.id)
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
        // Picked up by a thread, then stuck: a job still waiting in a queue has its own, longer
        // bound (audit 2026-10-10, finding 1; QueuedScanTest).
        jobs.markPickedUp(tenant.id, job.id)
        jobs.backdateStartedAt(job.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))

        reaper.reapStaleJobs()
        assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.FAILED)

        jobs.markRosterReady(tenant.id, job.id, seatCount = 5, committedMonthlyMinor = 1000L, unpricedSeatCount = 0)

        val stillFailed = jobs.find(tenant.id, job.id)!!
        assertThat(stillFailed.status).isEqualTo(ScanStatus.FAILED)
        assertThat(stillFailed.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
    }

    /**
     * **Contract changed with [ScanFailureWriter]** (README known gap 2). This previously
     * asserted that a job whose result-row delete threw was still left FAILED -- which is the
     * FAILED-with-orphaned-results state the ordering exists to prevent. The mark and the
     * delete now share a transaction, so a throwing delete rolls the mark back and the job
     * stays in flight for the next sweep to retry: self-healing, rather than permanently
     * inconsistent.
     *
     * The original point of the test survives and is asserted separately below: one job's
     * failure must not abort the sweep for every job after it in
     * [ScanJobRepository.staleJobs]'s list.
     */
    @Test
    fun `a failure clearing result rows rolls the mark back and leaves the job for the next sweep`() {
        val tenant = tenants.create("C-stale-delete-throws", "stale-delete-throws.test")
        val job = jobs.create(tenant.id, 90)
        // Picked up by a thread, then stuck: a job still waiting in a queue has its own, longer
        // bound (audit 2026-10-10, finding 1; QueuedScanTest).
        jobs.markPickedUp(tenant.id, job.id)
        jobs.backdateStartedAt(job.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))
        doThrow(RuntimeException("boom -- forced failure clearing result rows"))
            .whenever(results).deleteResults(any(), any())

        assertThatCode { reaper.reapStaleJobs() }.doesNotThrowAnyException()

        val afterFailedSweep = jobs.find(tenant.id, job.id)!!
        assertThat(afterFailedSweep.status)
            .describedAs("rolled back, not half-applied")
            .isEqualTo(ScanStatus.QUEUED)
        assertThat(afterFailedSweep.errorCode).isNull()

        // Self-healing: with the delete working again, the very next sweep reaps it.
        reset(results)
        reaper.reapStaleJobs()
        val afterHealthySweep = jobs.find(tenant.id, job.id)!!
        assertThat(afterHealthySweep.status).isEqualTo(ScanStatus.FAILED)
        assertThat(afterHealthySweep.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
    }

    /**
     * The reason the original delete-throws test existed, kept as its own assertion now that
     * the job in question is no longer reaped: one stale job failing must not abort the sweep
     * for every job after it in [ScanJobRepository.staleJobs]'s list.
     */
    @Test
    fun `one job failing to reap does not abort the rest of the sweep`() {
        val tenant = tenants.create("C-stale-sweep-continues", "stale-sweep-continues.test")
        val doomed = jobs.create(tenant.id, 90)
        val other = jobs.create(tenant.id, 120)
        listOf(doomed, other).forEach {
            jobs.markPickedUp(tenant.id, it.id)
            jobs.backdateStartedAt(it.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))
        }
        doThrow(RuntimeException("boom -- only this job's delete fails"))
            .whenever(results).deleteResults(eq(tenant.id), eq(doomed.id))

        assertThatCode { reaper.reapStaleJobs() }.doesNotThrowAnyException()

        assertThat(jobs.find(tenant.id, doomed.id)!!.status).isEqualTo(ScanStatus.QUEUED)
        assertThat(jobs.find(tenant.id, other.id)!!.status)
            .describedAs("the sweep must carry on past the job that threw")
            .isEqualTo(ScanStatus.FAILED)
    }

    /**
     * The other half of the same guarantee: if `markFailed` itself throws, that must be
     * logged, not left to escape [StaleJobReaper.reapStaleJobs] and take down the whole sweep
     * (and every job after this one in [ScanJobRepository.staleJobs]'s list) with it. There is
     * The job is left QUEUED, since the mark genuinely never landed. That absence is the
     * assertion: `doesNotThrowAnyException` alone would stay green if the `markFailed` call were
     * deleted from the sweep outright, because the stub that throws only fires when the call is
     * actually made -- the exact regression this test is named for would pass. So verify the
     * call happened AND that its effect did not land (Task 26 review finding).
     */
    @Test
    fun `a failure marking the job FAILED does not escape the sweep`() {
        val tenant = tenants.create("C-stale-mark-throws", "stale-mark-throws.test")
        val job = jobs.create(tenant.id, 90)
        // Picked up by a thread, then stuck: a job still waiting in a queue has its own, longer
        // bound (audit 2026-10-10, finding 1; QueuedScanTest).
        jobs.markPickedUp(tenant.id, job.id)
        jobs.backdateStartedAt(job.id, Instant.now().minus(StaleJobReaper.STALE_AFTER.plusMinutes(1)))
        doThrow(RuntimeException("boom -- forced failure marking FAILED"))
            .whenever(jobs).markFailed(any(), any(), any(), any())

        assertThatCode { reaper.reapStaleJobs() }.doesNotThrowAnyException()

        verify(jobs).markFailed(eq(tenant.id), eq(job.id), eq(StaleJobReaper.ERROR_CODE), any())
        val unmarked = jobs.find(tenant.id, job.id)!!
        assertThat(unmarked.status).isEqualTo(ScanStatus.QUEUED)
        assertThat(unmarked.errorCode).isNull()
    }
}

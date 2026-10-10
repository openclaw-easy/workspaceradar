package com.licencereclaim.scan

import com.licencereclaim.PostgresTestBase
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.TenantRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.Timestamp
import java.time.Instant

/**
 * A scan waiting in an executor queue is not an abandoned scan (audit 2026-10-10, finding 1).
 * The monitoring executor runs one scan at a time behind a queue of up to 50, and a job's
 * progress clock started at insert, so a scheduled scan could be reaped before it ever ran --
 * and meanwhile it blocked the admin's own scan (reused, or a 409).
 */
class QueuedScanTest(
    @Autowired val jobs: ScanJobRepository,
    @Autowired val tenants: TenantRepository,
    @Autowired val reaper: StaleJobReaper,
    @Autowired val orchestrator: ScanOrchestrator,
    @Autowired val jdbc: JdbcClient,
) : PostgresTestBase() {

    private fun age(jobId: java.util.UUID, by: java.time.Duration) {
        val then = Timestamp.from(Instant.now().minus(by))
        jdbc.sql("update scan_job set started_at = ?, last_progress_at = ? where id = ?").params(then, then, jobId).update()
    }

    @Test
    fun `a job still waiting in the queue is not reaped on the running-job bound`() {
        val tenant = tenants.create("C-q-wait", "q-wait.test")
        val waiting = jobs.createIfIdle(tenant.id, 90, ScanTrigger.SCHEDULED)!!
        age(waiting.id, StaleJobReaper.STALE_AFTER.plusMinutes(10))

        reaper.reapStaleJobs()

        assertThat(jobs.find(tenant.id, waiting.id)!!.status).isEqualTo(ScanStatus.QUEUED)
    }

    @Test
    fun `a job never picked up is still reaped once it is older than any live queue could hold it`() {
        val tenant = tenants.create("C-q-lost", "q-lost.test")
        val lost = jobs.createIfIdle(tenant.id, 90, ScanTrigger.SCHEDULED)!!
        age(lost.id, StaleJobReaper.QUEUED_STALE_AFTER.plusMinutes(1))

        reaper.reapStaleJobs()

        val reaped = jobs.find(tenant.id, lost.id)!!
        assertThat(reaped.status).isEqualTo(ScanStatus.FAILED)
        assertThat(reaped.errorCode).isEqualTo(StaleJobReaper.ERROR_CODE)
    }

    /** The long bound is for the monitoring queue only. An admin's scan queues behind at most a
     *  few others, so one still waiting after the running-job bound was lost with its JVM. */
    @Test
    fun `an admin's scan never picked up is reaped on the running-job bound, as before`() {
        val tenant = tenants.create("C-q-manual", "q-manual.test")
        val job = jobs.createIfIdle(tenant.id, 90, ScanTrigger.MANUAL)!!
        age(job.id, StaleJobReaper.STALE_AFTER.plusMinutes(1))

        reaper.reapStaleJobs()

        assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.FAILED)
    }

    @Test
    fun `a job a thread picked up is reaped on the running-job bound`() {
        val tenant = tenants.create("C-q-picked", "q-picked.test")
        val job = jobs.createIfIdle(tenant.id, 90, ScanTrigger.SCHEDULED)!!
        assertThat(jobs.markPickedUp(tenant.id, job.id)).isTrue()
        age(job.id, StaleJobReaper.STALE_AFTER.plusMinutes(1))

        reaper.reapStaleJobs()

        assertThat(jobs.find(tenant.id, job.id)!!.status).isEqualTo(ScanStatus.FAILED)
    }

    @Test
    fun `the pipeline stamps when it picked the job up`() {
        val tenant = tenants.create("C-q-stamp", "q-stamp.test")

        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)

        assertThat(job.pickedUpAt).isNotNull()
    }

    @Test
    fun `an admin's scan supersedes a scheduled scan still waiting in the queue`() {
        val tenant = tenants.create("C-q-supersede", "q-supersede.test")
        val scheduled = jobs.createIfIdle(tenant.id, 90, ScanTrigger.SCHEDULED)!!

        val manual = jobs.createIfIdle(tenant.id, 30, ScanTrigger.MANUAL)

        assertThat(manual).isNotNull()
        assertThat(jobs.inFlight(tenant.id)!!.id).isEqualTo(manual!!.id)
        val superseded = jobs.find(tenant.id, scheduled.id)!!
        assertThat(superseded.status).isEqualTo(ScanStatus.FAILED)
        assertThat(superseded.errorCode).isEqualTo(ScanJobRepository.SUPERSEDED)
        // Its queued task, when a thread finally reaches it, must find nothing to run.
        assertThat(jobs.markPickedUp(tenant.id, scheduled.id)).isFalse()
    }

    @Test
    fun `a scheduled scan already running is not superseded, and the admin is told it is busy`() {
        val tenant = tenants.create("C-q-running", "q-running.test")
        val scheduled = jobs.createIfIdle(tenant.id, 90, ScanTrigger.SCHEDULED)!!
        jobs.markPickedUp(tenant.id, scheduled.id)

        assertThat(jobs.createIfIdle(tenant.id, 30, ScanTrigger.MANUAL)).isNull()
        assertThat(jobs.find(tenant.id, scheduled.id)!!.status).isEqualTo(ScanStatus.QUEUED)
    }

    @Test
    fun `the monitoring sweep never supersedes anything`() {
        val tenant = tenants.create("C-q-sweep", "q-sweep.test")
        val manual = jobs.createIfIdle(tenant.id, 90, ScanTrigger.MANUAL)!!

        assertThat(jobs.createIfIdle(tenant.id, 90, ScanTrigger.SCHEDULED)).isNull()
        assertThat(jobs.find(tenant.id, manual.id)!!.status).isEqualTo(ScanStatus.QUEUED)
    }

    @Test
    fun `an admin is not handed a scheduled scan that is still waiting in the queue`() {
        val tenant = tenants.create("C-q-reuse", "q-reuse.test")
        jobs.createIfIdle(tenant.id, 90, ScanTrigger.SCHEDULED)!!

        assertThat(jobs.reusableJob(tenant.id, 90, Instant.now().minusSeconds(600))).isNull()
    }

    @Test
    fun `an admin is handed a scheduled scan that is already running`() {
        val tenant = tenants.create("C-q-reuse-run", "q-reuse-run.test")
        val running = jobs.createIfIdle(tenant.id, 90, ScanTrigger.SCHEDULED)!!
        jobs.markPickedUp(tenant.id, running.id)

        assertThat(jobs.reusableJob(tenant.id, 90, Instant.now().minusSeconds(600))!!.id).isEqualTo(running.id)
    }
}

package com.licencereclaim.scan

import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * Item 9 of the batch-2 fix wave: a minimal stale-job reaper. Every failure path *inside*
 * [ScanOrchestrator.runPipeline] is guarded -- see [ScanOrchestrator]'s own KDoc -- but none of
 * that helps a job that never reaches `runPipeline`'s `catch` at all: a JVM restart or a
 * deploy mid-scan, or a Google call that genuinely hangs forever (see item 8's HTTP timeouts
 * for why that should now be rare, not impossible), strands the job at
 * [com.licencereclaim.persistence.ScanStatus.QUEUED] or
 * [com.licencereclaim.persistence.ScanStatus.ROSTER_READY] permanently. The UI has no way to
 * distinguish "still running" from "abandoned" and polls forever.
 *
 * This is deliberately NOT a full reaper -- no attempt to detect a hung call mid-flight, no
 * per-job heartbeat, no cancellation of a thread actually still running. It is a sweep that
 * gives a job old enough to be implausible a terminal status, reusing exactly the ordering
 * [ScanOrchestrator]'s own `failJob` uses: delete stage-2 result rows before marking the job
 * failed, so a swept job never has a complete result set sitting behind a FAILED status (same
 * invariant, same reason -- see that method's KDoc).
 */
@Component
class StaleJobReaper(
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
) {

    private val log = LoggerFactory.getLogger(StaleJobReaper::class.java)

    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = SWEEP_INTERVAL_MS)
    fun reapStaleJobs() {
        val cutoff = Instant.now().minus(STALE_AFTER)
        val stale = jobs.staleJobs(cutoff)
        stale.forEach { job ->
            try {
                results.deleteResults(job.tenantId, job.id)
            } catch (e: Exception) {
                log.error("failed to clear result rows for stale scan {} tenant {} before reaping", job.id, job.tenantId, e)
            }
            try {
                jobs.markFailed(job.tenantId, job.id, ERROR_CODE, "no progress since ${job.id} was created; swept as abandoned")
                log.warn("reaped stale scan {} for tenant {} ({}) -- stuck at its last status since before {}", job.id, job.tenantId, ERROR_CODE, cutoff)
            } catch (e: Exception) {
                log.error("failed to mark stale scan {} tenant {} as FAILED ({}) -- job may remain stranded", job.id, job.tenantId, ERROR_CODE, e)
            }
        }
    }

    companion object {
        const val ERROR_CODE = "SCAN_ABANDONED"

        /** A scan's own HTTP timeouts (item 8) bound any single Google call to well under a
         *  minute; a job still QUEUED/ROSTER_READY half an hour after it started is not "slow",
         *  it is abandoned -- the JVM that was running it is gone. */
        val STALE_AFTER: Duration = Duration.ofMinutes(30)

        /** Frequent enough that an abandoned job doesn't sit unreaped for long, cheap enough
         *  (an indexed range scan over scan_job) to run this often. */
        const val SWEEP_INTERVAL_MS: Long = 5 * 60 * 1000L
    }
}

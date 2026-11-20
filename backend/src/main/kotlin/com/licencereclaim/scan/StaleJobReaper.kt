package com.licencereclaim.scan

import com.licencereclaim.persistence.ScanJobRepository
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
 * gives a job old enough to be implausible a terminal status. The mark and the result-row
 * delete both go through [ScanFailureWriter], which performs them in one transaction and in
 * that order -- closing the race where this sweep deleted a job's results a millisecond before
 * discovering it had already finished. See that class's KDoc for the full shape of the bug.
 */
@Component
class StaleJobReaper(
    private val jobs: ScanJobRepository,
    private val failures: ScanFailureWriter,
) {

    private val log = LoggerFactory.getLogger(StaleJobReaper::class.java)

    @Scheduled(fixedDelayString = SWEEP_INTERVAL, initialDelayString = SWEEP_INTERVAL)
    fun reapStaleJobs() {
        val now = Instant.now()
        val cutoff = now.minus(STALE_AFTER)
        val stale = jobs.staleJobs(cutoff, now.minus(QUEUED_STALE_AFTER))
        stale.forEach { job ->
            try {
                val reaped = failures.failAndClear(
                    job.tenantId, job.id, ERROR_CODE,
                    "no progress since its last stamp; swept as abandoned",
                )
                if (reaped) {
                    log.warn("reaped stale scan {} for tenant {} ({}) -- stuck at its last status since before {}", job.id, job.tenantId, ERROR_CODE, cutoff)
                } else {
                    // Not an error: the job finished between this sweep's read and its write.
                    // Its results are deliberately untouched -- see [ScanFailureWriter].
                    log.info("stale scan {} for tenant {} reached a terminal status before the sweep could reap it; left alone", job.id, job.tenantId)
                }
            } catch (e: Exception) {
                log.error("failed to reap stale scan {} tenant {} ({}) -- job may remain stranded", job.id, job.tenantId, ERROR_CODE, e)
            }
        }
    }

    companion object {
        const val ERROR_CODE = "SCAN_ABANDONED"

        /** A scan's own HTTP timeouts (item 8) bound any single Google call to well under a
         *  minute; a job still QUEUED/ROSTER_READY half an hour after it started is not "slow",
         *  it is abandoned -- the JVM that was running it is gone. */
        val STALE_AFTER: Duration = Duration.ofMinutes(30)

        /**
         * The bound for a SCHEDULED job still QUEUED that no thread has picked up (audit
         * 2026-10-10, finding 1); an admin's scan keeps [STALE_AFTER].
         * Waiting is not abandonment: the monitoring executor runs one scan at a time behind a
         * queue of up to 50, so a scheduled scan can legitimately wait hours, and reaping it at
         * [STALE_AFTER] failed it before it ran. A graceful shutdown already fails what its queue
         * held ([ScanOrchestrator.failUnfinishedScansOnShutdown]); this catches only a job whose
         * JVM died without one. Six hours is 50 queued scans at seven minutes each.
         */
        val QUEUED_STALE_AFTER: Duration = Duration.ofHours(6)

        /** Frequent enough that an abandoned job doesn't sit unreaped for long, cheap enough
         *  (an indexed range scan over scan_job) to run this often. */
        const val SWEEP_INTERVAL_MS: Long = 5 * 60 * 1000L

        /**
         * Ruling 489: [SWEEP_INTERVAL_MS] unless `licencereclaim.stale-job-sweep-interval-ms` says otherwise. The test suite sets a
         * day (`PostgresTestBase`), as it does the action sweep's: every cached context has its own sweep over the one database,
         * and it failed a job a test had backdated to make it look busy.
         */
        const val SWEEP_INTERVAL = "\${licencereclaim.stale-job-sweep-interval-ms:$SWEEP_INTERVAL_MS}"
    }
}

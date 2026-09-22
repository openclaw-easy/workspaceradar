package com.licencereclaim.scan

import com.licencereclaim.persistence.EvidenceRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * Spec section 13's 30-day `scan_evidence` retention (item 3 of the batch-2 fix wave).
 * [EvidenceRepository.prune] existed with no caller and [com.licencereclaim.LicenceReclaimApplication]
 * had no [org.springframework.scheduling.annotation.EnableScheduling] -- so retention never
 * actually ran. `scan_evidence` holds full Directory responses (every employee's email, org
 * unit, creation and last-login time) recorded by an EU-hosted product; without this sweep it
 * is retained indefinitely rather than for the 30 days the spec promises.
 *
 * [RETENTION] is named rather than a literal buried in the [Scheduled] annotation or inline at
 * the call site, so the retention window is one place to read or change, not a magic number
 * duplicated across a cron string and a call.
 */
@Component
class RetentionScheduler(private val evidence: EvidenceRepository) {

    private val log = LoggerFactory.getLogger(RetentionScheduler::class.java)

    @Scheduled(fixedDelay = SWEEP_INTERVAL_MS, initialDelay = SWEEP_INTERVAL_MS)
    fun pruneExpiredEvidence() {
        val cutoff = Instant.now().minus(RETENTION)
        val removed = evidence.prune(cutoff)
        if (removed > 0) {
            log.info("pruned {} scan_evidence row(s) older than {}", removed, cutoff)
        }
    }

    companion object {
        /** Spec section 13. */
        val RETENTION: Duration = Duration.ofDays(30)

        /** Once a day is often enough for a 30-day retention window -- this is a background
         *  hygiene sweep, not a latency-sensitive path. */
        const val SWEEP_INTERVAL_MS: Long = 24 * 60 * 60 * 1000L
    }
}

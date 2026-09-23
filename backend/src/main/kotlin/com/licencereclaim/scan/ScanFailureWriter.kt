package com.licencereclaim.scan

import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * The single place a scan is moved to `FAILED` and its stage-2 result rows are cleared.
 *
 * **The bug this closes** (README known gap 2, carried since batch 2). Both failure paths --
 * [StaleJobReaper.reapStaleJobs] and [ScanOrchestrator]'s own `failJob` -- used to delete the
 * result rows *first* and then call [ScanJobRepository.markFailed], whose UPDATE is guarded by
 * `status in (QUEUED, ROSTER_READY)`. That guard correctly refuses to flip a job that finished
 * in the meantime -- but it runs *after* the delete. A job that reached `COMPLETE` in the
 * millisecond between the two therefore kept its `COMPLETE` status and lost its verdicts,
 * savings lines and activity rows: a scan that says it succeeded, with nothing behind it. For
 * a product whose ninth rule is "evidence before claims", that is the worst possible shape of
 * failure -- the claim survives and the evidence does not.
 *
 * **The ordering, inverted, and why it is safe.** Mark first; delete only when the guarded
 * UPDATE actually claimed the row. The invariant the old ordering protected -- never leave a
 * `FAILED` job with a complete-looking result set behind it -- still holds, because both
 * statements run in one transaction: if the delete throws, the mark rolls back with it and the
 * job is left in flight for the next sweep to retry. Neither half can be observed alone.
 *
 * [failAndClear] returns whether this call is the one that failed the job, so a caller can
 * tell "I reaped it" from "something else got there first" -- a distinction the old void
 * [ScanJobRepository.markFailed] silently discarded.
 */
@Component
class ScanFailureWriter(
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
) {

    @Transactional
    fun failAndClear(tenantId: UUID, jobId: UUID, errorCode: String, detail: String?): Boolean {
        if (!jobs.markFailed(tenantId, jobId, errorCode, detail)) return false
        results.deleteResults(tenantId, jobId)
        return true
    }
}

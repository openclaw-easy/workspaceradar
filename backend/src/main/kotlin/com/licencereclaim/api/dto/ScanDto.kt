package com.licencereclaim.api.dto

import com.licencereclaim.persistence.ScanStatus
import java.time.LocalDate
import java.util.UUID

/** `POST /api/v1/scans` request body. [thresholdDays] is optional; the controller applies
 *  [com.licencereclaim.dormancy.DormancyEngine.DEFAULT_THRESHOLD_DAYS] when it is absent.
 *
 *  [force] opts out of the reuse rule in
 *  [com.licencereclaim.persistence.ScanJobRepository.reusableJob] and always starts a new scan.
 *  It exists because reuse is the right default but the wrong answer sometimes: an admin who
 *  has just fixed a licence assignment in the Admin console wants to see that change, not the
 *  answer from six minutes ago. Absent means false -- a client that knows nothing about this
 *  flag gets the quota-safe behaviour. */
data class ScanCreateRequestDto(val thresholdDays: Int? = null, val force: Boolean = false)

/**
 * `POST /api/v1/scans` response body -- 202 Accepted, {jobId, reused}.
 *
 * [reused] is true when no new scan was started and [jobId] names one the tenant already had
 * (see [com.licencereclaim.persistence.ScanJobRepository.reusableJob]). The status code is 202
 * either way: from the caller's side the contract is identical -- poll this job id -- and a
 * client that ignores [reused] entirely still behaves correctly. It is reported rather than
 * hidden so a UI can say "showing your scan from 16:42" instead of implying it just ran, which
 * would be the same class of quiet dishonesty as an unqualified savings total. */
data class ScanCreatedDto(val jobId: UUID, val reused: Boolean = false)

/** `GET /api/v1/scans`: the scan to look at when none may be started. Null: this domain has no scan. */
data class LatestScanDto(val jobId: UUID?)

/**
 * `GET /api/v1/scans/{id}` -- status, stage, snapshot date, confidence (spec section 10).
 *
 * [status] alone carries "stage": QUEUED/ROSTER_READY are the two pipeline stages in flight,
 * COMPLETE/PARTIAL/FAILED are the terminal ones. The roster figures ([seatCount],
 * [committedMonthly], [unpricedSeatCount]) come from `scan_job` directly and are populated as
 * soon as [ScanStatus.ROSTER_READY] lands -- this endpoint can report committed spend before
 * dormancy has even run, which is the whole point of the two-stage paint. They are never a
 * savings figure; see `GET /api/v1/scans/{id}/savings` for that.
 *
 * [degradedVerdictCount] is the job-level confidence signal: zero while no dormancy verdicts
 * exist yet, and otherwise the verdicts judged on incomplete evidence. A [ScanStatus.PARTIAL]
 * job usually has some, but not always: a seat seen active needs no complete report set.
 */
data class ScanStatusDto(
    val jobId: UUID,
    val status: ScanStatus,
    val thresholdDays: Int,
    val snapshotDate: LocalDate?,
    val seatCount: Int?,
    val committedMonthly: MoneyDto?,
    val unpricedSeatCount: Int?,
    val degradedVerdictCount: Int,
    val errorCode: String?,
)

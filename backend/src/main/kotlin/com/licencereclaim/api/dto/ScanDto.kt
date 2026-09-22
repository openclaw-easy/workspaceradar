package com.licencereclaim.api.dto

import com.licencereclaim.persistence.ScanStatus
import java.time.LocalDate
import java.util.UUID

/** `POST /api/v1/scans` request body. [thresholdDays] is optional; the controller applies
 *  [com.licencereclaim.dormancy.DormancyEngine.DEFAULT_THRESHOLD_DAYS] when it is absent. */
data class ScanCreateRequestDto(val thresholdDays: Int? = null)

/** `POST /api/v1/scans` response body -- 202 Accepted, {jobId}. */
data class ScanCreatedDto(val jobId: UUID)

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
 * exist yet, and non-zero exactly when [status] is [ScanStatus.PARTIAL] (a verdict was judged
 * from an incomplete set of sample dates).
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

package com.licencereclaim.api

import com.licencereclaim.api.dto.JobEvidenceDto
import com.licencereclaim.api.dto.SampledDateDto
import com.licencereclaim.api.dto.SeatPageDto
import com.licencereclaim.api.dto.SeatSignalsDto
import com.licencereclaim.api.dto.SignalDto
import com.licencereclaim.api.dto.toDto
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.ReclamationCalculator
import jakarta.servlet.http.HttpSession
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/seats` and `GET /api/v1/seats/{id}/evidence` (spec section 10).
 * Export (`seats.csv`) and settings belong to Task 18 -- neither is built here.
 */
@RestController
class SeatController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val results: ScanResultRepository,
    private val seats: SeatRepository,
    private val evidence: EvidenceRepository,
) {

    /**
     * [page] is 0-based; [size] is capped at [MAX_PAGE_SIZE] so an unbounded query string can
     * never turn one request into an unbounded result set.
     * [com.licencereclaim.persistence.ScanResultRepository.seatRows] orders deterministically
     * by `primary_email, seat_id`, which is what makes paging through this endpoint stable.
     *
     * A [ScanStatus.FAILED] job throws [ScanFailedException] (409), the same treatment the
     * savings endpoint gets, for the same reason: Task 15 deletes a failed job's result rows,
     * so a bare `200 {totalCount: 0, seats: []}` would be indistinguishable from "this domain
     * genuinely has no seats".
     */
    @GetMapping("/api/v1/scans/{id}/seats")
    fun seatsForScan(
        @PathVariable id: UUID,
        @RequestParam(required = false) state: DormancyState?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        session: HttpSession,
    ): ResponseEntity<SeatPageDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val pageNumber = normalizedPage(page)
        val pageSize = normalizedSize(size)
        val total = results.seatRowCount(tenantId, job.id, state)
        val rows = results.seatRows(tenantId, job.id, state, limit = pageSize, offset = pageNumber * pageSize)
        val degradedCount = results.verdicts(tenantId, job.id).count { it.confidence == Confidence.DEGRADED }

        return ResponseEntity.ok(
            SeatPageDto(
                jobId = job.id,
                status = job.status,
                snapshotDate = job.usageSnapshotDate,
                degradedVerdictCount = degradedCount,
                planType = tenant.planType,
                renewalDate = tenant.renewalDate,
                page = pageNumber,
                size = pageSize,
                totalCount = total,
                seats = rows.map { it.toDto(tenant.currency) },
            ),
        )
    }

    /**
     * Rule 9: the job's evidence bundle behind this seat's current verdict (see
     * [JobEvidenceDto]'s KDoc for why "behind this seat" cannot mean "filtered to this seat" --
     * `scan_evidence` has no `seat_id` column). Resolves to the most recent job that actually
     * judged this seat -- see
     * [com.licencereclaim.persistence.ScanResultRepository.latestJobIdForSeat]'s KDoc for why
     * that is not simply the tenant's most recent job. Paginated the same way the seat list is,
     * with the same [MAX_PAGE_SIZE] cap.
     */
    @GetMapping("/api/v1/seats/{id}/evidence")
    fun evidenceForSeat(
        @PathVariable id: UUID,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        session: HttpSession,
    ): ResponseEntity<JobEvidenceDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        seats.find(tenantId, id) ?: return ResponseEntity.notFound().build()

        val pageNumber = normalizedPage(page)
        val pageSize = normalizedSize(size)
        val jobId = results.latestJobIdForSeat(tenantId, id)
            ?: return ResponseEntity.ok(
                JobEvidenceDto(seatId = id, jobId = null, page = pageNumber, size = pageSize, totalCount = 0, rows = emptyList()),
            )

        val total = evidence.count(tenantId, jobId)
        val rows = evidence.page(tenantId, jobId, limit = pageSize, offset = pageNumber * pageSize).map { it.toDto() }
        return ResponseEntity.ok(
            JobEvidenceDto(seatId = id, jobId = jobId, page = pageNumber, size = pageSize, totalCount = total, rows = rows),
        )
    }

    /**
     * `GET /api/v1/seats/{id}/signals` (Rule 9's evidence drawer, Task 19) -- the full per-seat
     * activity trail behind [com.licencereclaim.api.dto.SeatSignalsDto]'s verdict summary.
     * Batch 2 left `seat_activity` write-only; this is what ends that. Same guard order and
     * job resolution as [evidenceForSeat]: 401 on a stale session, 404 for a seat that does not
     * belong to this tenant, resolved to the most recent job that actually judged this seat
     * ([com.licencereclaim.persistence.ScanResultRepository.latestJobIdForSeat]) -- unlike
     * [evidenceForSeat], a seat with no such job 404s outright rather than serving an empty
     * body, because [com.licencereclaim.api.dto.SeatSignalsDto.jobId] is not nullable: there is
     * no verdict to describe without one.
     *
     * [com.licencereclaim.scan.ReclamationCalculator.sampleDates] is called directly rather
     * than reading a persisted list -- `scan_job` already carries
     * [com.licencereclaim.persistence.ScanJob.usageSnapshotDate] and
     * [com.licencereclaim.persistence.ScanJob.thresholdDays], and the function is pure and
     * already public, so recomputing it here is cheaper than persisting a second copy of
     * something fully determined by two columns this job already has. `.sorted()` re-orders
     * its newest-first result to oldest-first -- see
     * [com.licencereclaim.api.dto.SeatSignalsDto.sampledDates]'s KDoc for why.
     *
     * Every sampled date is rendered as one [com.licencereclaim.api.dto.SampledDateDto] no
     * matter whether [com.licencereclaim.persistence.ScanResultRepository.signalsForSeat]
     * returned rows for it: `fetched = false` with an EMPTY `signals` list for a date with no
     * rows, `fetched = true` with a non-empty list otherwise -- the two cases are different
     * shapes, never collapsed into one flag or one fabricated placeholder value (see that
     * type's KDoc for why an earlier, rejected version of this endpoint got that wrong).
     */
    @GetMapping("/api/v1/seats/{id}/signals")
    fun signalsForSeat(@PathVariable id: UUID, session: HttpSession): ResponseEntity<SeatSignalsDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val seat = seats.find(tenantId, id) ?: return ResponseEntity.notFound().build()

        val jobId = results.latestJobIdForSeat(tenantId, id) ?: return ResponseEntity.notFound().build()
        val job = jobs.find(tenantId, jobId) ?: return ResponseEntity.notFound().build()
        val snapshotDate = job.usageSnapshotDate ?: return ResponseEntity.notFound().build()
        val verdict = results.verdicts(tenantId, jobId).firstOrNull { it.seatId == id }
            ?: return ResponseEntity.notFound().build()

        val sampledDatesOldestFirst = ReclamationCalculator.sampleDates(snapshotDate, job.thresholdDays).sorted()
        val rowsByDate = results.signalsForSeat(tenantId, id, jobId).groupBy { it.reportDate }
        val sampledDates = sampledDatesOldestFirst.map { date ->
            val rows = rowsByDate[date].orEmpty()
            SampledDateDto(
                reportDate = date,
                fetched = rows.isNotEmpty(),
                signals = rows.map { SignalDto(it.signalKey, it.lastActiveAt) },
            )
        }

        return ResponseEntity.ok(
            SeatSignalsDto(
                seatId = id,
                jobId = jobId,
                primaryEmail = seat.primaryEmail,
                state = verdict.state,
                confidence = verdict.confidence,
                daysInactive = verdict.daysInactive,
                lastActivityAt = verdict.lastActivityAt,
                determiningSignal = verdict.determiningSignal,
                sampledDates = sampledDates,
            ),
        )
    }
}

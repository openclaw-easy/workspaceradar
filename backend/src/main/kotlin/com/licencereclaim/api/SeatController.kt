package com.licencereclaim.api

import com.licencereclaim.api.dto.JobEvidenceDto
import com.licencereclaim.api.dto.SeatPageDto
import com.licencereclaim.api.dto.toDto
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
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
}

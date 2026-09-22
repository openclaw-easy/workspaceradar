package com.licencereclaim.api

import com.licencereclaim.api.dto.SeatEvidenceDto
import com.licencereclaim.api.dto.SeatPageDto
import com.licencereclaim.api.dto.toDto
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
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
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.notFound().build()

        val pageNumber = page.coerceAtLeast(0)
        val pageSize = size.coerceIn(1, MAX_PAGE_SIZE)
        val total = results.seatRowCount(tenantId, job.id, state)
        val rows = results.seatRows(tenantId, job.id, state, limit = pageSize, offset = pageNumber * pageSize)

        return ResponseEntity.ok(
            SeatPageDto(
                jobId = job.id,
                page = pageNumber,
                size = pageSize,
                totalCount = total,
                seats = rows.map { it.toDto(tenant.currency) },
            ),
        )
    }

    /** Rule 9: the raw Google responses behind this seat's current verdict. Resolves to the
     *  most recent job that actually judged this seat -- see
     *  [com.licencereclaim.persistence.ScanResultRepository.latestJobIdForSeat]'s KDoc for why
     *  that is not simply the tenant's most recent job. */
    @GetMapping("/api/v1/seats/{id}/evidence")
    fun evidenceForSeat(@PathVariable id: UUID, session: HttpSession): ResponseEntity<SeatEvidenceDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        seats.find(tenantId, id) ?: return ResponseEntity.notFound().build()

        val jobId = results.latestJobIdForSeat(tenantId, id)
            ?: return ResponseEntity.ok(SeatEvidenceDto(seatId = id, jobId = null, rows = emptyList()))

        val rows = evidence.all(tenantId, jobId).map { it.toDto() }
        return ResponseEntity.ok(SeatEvidenceDto(seatId = id, jobId = jobId, rows = rows))
    }

    private companion object {
        const val MAX_PAGE_SIZE = 200
    }
}

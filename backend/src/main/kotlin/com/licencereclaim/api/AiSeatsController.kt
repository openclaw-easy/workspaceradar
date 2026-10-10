package com.licencereclaim.api

import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.api.dto.AiSeatDto
import com.licencereclaim.api.dto.AiSeatsDto
import com.licencereclaim.api.dto.AiViewState
import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.billing.PaidFeature
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/ai-seats` -- the AI seat view for one scan (docs/FEATURES.md, Batch 4
 * feature 1). Tenant-scoped like every other read: another tenant's job id is a 404, never a
 * confirmation that it exists. A FAILED scan is a 409, same as its savings.
 */
@RestController
@RequestMapping("/api/v1/scans")
class AiSeatsController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val aiSeats: AiSeatRepository,
) {

    @PaidFeature
    @GetMapping("/{id}/ai-seats")
    fun aiSeats(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<AiSeatsDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        val scan = aiSeats.scan(tenantId, id)
        val state = when {
            !finished -> AiViewState.PENDING
            scan == null -> AiViewState.NOT_RECORDED
            !scan.assignmentsFetched -> AiViewState.UNAVAILABLE
            else -> AiViewState.READY
        }
        val seats = if (state == AiViewState.READY) aiSeats.seats(tenantId, id) else emptyList()

        val noActivity = seats.filter { it.verdict == AiSeatVerdict.NO_ACTIVITY_IN_APPS }
        val pricedNoActivity = noActivity.mapNotNull { it.monthlyAmountMinor }
        return ResponseEntity.ok(
            AiSeatsDto(
                jobId = job.id,
                status = job.status,
                state = state,
                unavailableReason = scan?.takeIf { !it.assignmentsFetched }?.unavailableReason,
                activityFetched = scan?.activityFetched,
                activityUnavailableReason = scan?.takeIf { it.assignmentsFetched && it.activityFetched == false }?.unavailableReason,
                windowStart = scan?.windowStart,
                windowEnd = scan?.windowEnd,
                windowDegraded = scan?.windowDegraded ?: false,
                seatCount = seats.size,
                inUseCount = seats.count { it.verdict == AiSeatVerdict.IN_USE },
                noActivityCount = noActivity.size,
                notJudgedCount = seats.count { it.verdict == AiSeatVerdict.NOT_JUDGED },
                // Only priced seats are summed, in minor units; an unpriced seat is counted
                // separately and never folded in as zero (Rule 3).
                noActivityMonthlyCost = pricedNoActivity.takeIf { it.isNotEmpty() }?.let { MoneyDto(it.sum(), tenant.currency) },
                noActivityUnpricedCount = noActivity.size - pricedNoActivity.size,
                seats = seats.map {
                    AiSeatDto(
                        seatId = it.seatId,
                        primaryEmail = it.primaryEmail,
                        skuId = it.skuId,
                        skuName = it.skuName,
                        verdict = it.verdict,
                        notJudgedReason = it.notJudgedReason,
                        geminiEventCount = it.geminiEventCount,
                        lastGeminiActivityAt = it.lastGeminiActivityAt,
                        monthlyCost = it.monthlyAmountMinor?.let { minor -> MoneyDto(minor, it.currency) },
                        provenance = it.provenance,
                    )
                },
            ),
        )
    }
}

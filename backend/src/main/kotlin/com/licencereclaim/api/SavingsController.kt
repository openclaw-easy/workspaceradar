package com.licencereclaim.api

import com.licencereclaim.api.dto.SavingsDto
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.savings.SavingsEngine
import com.licencereclaim.savings.SeatSavings
import jakarta.servlet.http.HttpSession
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/savings` -- the headline figure and its provenance breakdown (spec
 * section 10). `savings_line` and `dormancy_verdict` carry only stage 2's rows -- this
 * reconstructs the exact same [com.licencereclaim.savings.SavingsSummary]
 * [com.licencereclaim.scan.DormancyStage] computed at scan time, from the persisted rows,
 * rather than persisting a second, potentially-diverging copy of the summary itself.
 *
 * Three status branches, none of which is allowed to produce a real-looking zero it does not
 * mean (see [SavingsDto]'s KDoc):
 *
 *  - [ScanStatus.FAILED] -- throws [ScanFailedException]; [ApiExceptionHandler] turns that into
 *    409, never a 200 with an empty figure.
 *  - [ScanStatus.QUEUED] / [ScanStatus.ROSTER_READY] -- dormancy has not run; no verdict rows
 *    exist yet, so [SavingsDto.notYetComputed] is returned with both money fields `null`.
 *  - [ScanStatus.COMPLETE] / [ScanStatus.PARTIAL] -- the real reconstruction below.
 */
@RestController
@RequestMapping("/api/v1/scans")
class SavingsController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val results: ScanResultRepository,
    private val savingsEngine: SavingsEngine,
) {

    @GetMapping("/{id}/savings")
    fun savings(@PathVariable id: UUID, session: HttpSession): ResponseEntity<SavingsDto> {
        val tenantId = session.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()

        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val verdicts = results.verdicts(tenantId, id)
        val degradedCount = verdicts.count { it.confidence == Confidence.DEGRADED }

        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) {
            return ResponseEntity.ok(SavingsDto.notYetComputed(job, tenant, degradedCount))
        }

        val licencesBySeat = results.savingsLines(tenantId, id).groupBy { it.seatId }
        val seats = verdicts.map { SeatSavings(it, licencesBySeat[it.seatId].orEmpty()) }
        val summary = savingsEngine.summarise(seats, tenant.planType, tenant.renewalDate, tenant.currency)
        val pricedAt = results.maxPricedAt(tenantId, id)
        val lastLoginMisleading = results.lastLoginMisleadingCount(tenantId, id, job.usageSnapshotDate)

        return ResponseEntity.ok(
            SavingsDto.from(job, summary, degradedCount, pricedAt, lastLoginMisleading),
        )
    }
}

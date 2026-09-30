package com.licencereclaim.api

import com.licencereclaim.api.dto.SavingsDto
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.SavingsReader
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/savings` -- the headline figure and its provenance breakdown (spec
 * section 10). The figure itself is rebuilt by [SavingsReader], which the PDF report shares.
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
    private val savingsReader: SavingsReader,
) {

    @GetMapping("/{id}/savings")
    fun savings(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<SavingsDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()

        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val reading = savingsReader.read(tenant, job)
        val summary = reading.summary
            ?: return ResponseEntity.ok(SavingsDto.notYetComputed(job, tenant, reading.degradedVerdictCount))

        return ResponseEntity.ok(
            SavingsDto.from(job, summary, reading.degradedVerdictCount, reading.pricedAt, reading.lastLoginMisleadingCount),
        )
    }
}

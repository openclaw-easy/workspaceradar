package com.licencereclaim.api

import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.SharedMailboxDto
import com.licencereclaim.api.dto.SharedMailboxesDto
import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.SharedMailboxService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** Shared role mailboxes on paid seats (feature 16). Tenant-scoped off the session. */
@RestController
class SharedMailboxController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val mailboxes: SharedMailboxService,
) {

    @GetMapping("/api/v1/scans/{id}/shared-mailboxes")
    fun sharedMailboxes(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<SharedMailboxesDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) {
            return ResponseEntity.ok(
                SharedMailboxesDto(id, "PENDING", emptyList(), null, 0, emptyMap(), BankedRealisation.DEPENDS_ON_PLAN, tenant.renewalDate),
            )
        }
        val found = mailboxes.find(tenant, id)
        fun money(minor: Long?) = minor?.let { MoneyDto(it, tenant.currency) }
        return ResponseEntity.ok(
            SharedMailboxesDto(
                jobId = id,
                state = "READY",
                candidates = found.candidates.map { SharedMailboxDto(it.seatId, it.primaryEmail, money(it.monthlyMinor), it.provenance) },
                monthlyValue = money(found.monthlyMinor),
                unpricedCount = found.unpricedCount,
                byProvenance = found.byProvenance.mapValues { MoneyDto(it.value, tenant.currency) },
                realisation = found.realisation,
                renewalDate = tenant.renewalDate,
            ),
        )
    }
}

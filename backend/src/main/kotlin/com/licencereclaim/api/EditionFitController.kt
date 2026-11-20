package com.licencereclaim.api

import com.licencereclaim.agent.DomainStorageReader
import com.licencereclaim.agent.StorageCheck
import com.licencereclaim.api.dto.EditionFitDto
import com.licencereclaim.api.dto.MoneyDto
import com.licencereclaim.api.dto.StoragePressureDto
import com.licencereclaim.google.ReadState
import com.licencereclaim.persistence.CustomerReportRepository
import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.scan.EditionFitService
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** Is the whole domain on a bigger edition than it needs (feature 15)? Tenant-scoped off the session. */
@RestController
class EditionFitController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val editionFit: EditionFitService,
    private val customerReports: CustomerReportRepository,
    private val storage: DomainStorageReader,
) {
    private val log = LoggerFactory.getLogger(EditionFitController::class.java)

    @GetMapping("/api/v1/scans/{id}/edition-fit")
    fun editionFit(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<EditionFitDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        val assessed = if (finished) editionFit.assess(tenant, id) else null
        // Batch C review: the storage line is an extra beside the card; if its read fails, the line is left out, never the card.
        val pressure = if (finished) {
            try {
                storagePressure(tenantId, id)
            } catch (e: Exception) {
                log.warn("Storage pressure for tenant {} scan {} could not be read ({}); the edition check is served without it", tenantId, id, e.javaClass.simpleName)
                null
            }
        } else {
            null
        }
        fun empty(state: String) = EditionFitDto(
            id, state, null, null, null, 0, 0, null, null, null, null, null, null,
            BankedRealisation.DEPENDS_ON_PLAN, tenant.renewalDate, emptyList(), pressure,
        )
        if (!finished) return ResponseEntity.ok(empty("PENDING"))
        val (record, fit) = assessed ?: return ResponseEntity.ok(empty("NOT_RECORDED"))
        return ResponseEntity.ok(
            EditionFitDto(
                jobId = id,
                state = fit.state.name,
                reason = fit.reason,
                current = fit.current,
                target = fit.target,
                seats = fit.seats,
                keptSeats = fit.keptSeats,
                usedMb = fit.usedMb,
                targetPoolMb = fit.targetPoolMb,
                storageReportDate = record.storageReportDate.takeIf { record.storageFetched },
                vaultUsed = fit.vaultUsed,
                monthlySaving = fit.monthlySavingMinor?.let { MoneyDto(it, tenant.currency) },
                provenance = fit.provenance,
                realisation = fit.realisation,
                renewalDate = tenant.renewalDate,
                caveats = fit.caveats,
                storagePressure = pressure,
            ),
        )
    }

    /** Spec 2026-11-20 §6: a separate read from the edition check's, each with its own date; neither changes the other. */
    private fun storagePressure(tenantId: UUID, jobId: UUID): StoragePressureDto {
        val bands = customerReports.find(tenantId, jobId)
        val read = bands?.takeIf { it.bandsState == ReadState.READ }
        val pool = StorageCheck.pool(storage.forScan(tenantId, jobId))
        return StoragePressureDto(
            bandsState = bands?.bandsState,
            bandsReportDate = read?.bandsReportDate,
            usersQuotaLt50 = read?.usersQuotaLt50,
            usersQuota50To80 = read?.usersQuota50To80,
            usersQuotaGe80 = read?.usersQuotaGe80,
            usedMb = pool?.usedMb,
            poolMb = pool?.poolMb,
        )
    }
}

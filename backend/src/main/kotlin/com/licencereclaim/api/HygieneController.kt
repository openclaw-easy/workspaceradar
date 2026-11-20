package com.licencereclaim.api

import com.licencereclaim.api.dto.HygieneDto
import com.licencereclaim.api.dto.HygieneViewState
import com.licencereclaim.api.dto.SeatHygieneDto
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/hygiene` (docs/FEATURES.md, Batch 4 feature 4). Tenant-scoped like
 * every read: 401 without a session, 404 across tenants, 409 on a FAILED scan.
 */
@RestController
class HygieneController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val seats: SeatRepository,
    private val hygiene: HygieneRepository,
    private val engine: HygieneEngine,
    private val forwarding: com.licencereclaim.persistence.ForwardingRepository,
    private val gates: com.licencereclaim.config.FeatureGates,
    private val securityReads: com.licencereclaim.persistence.SecurityReadRepository,
) {
    private val log = org.slf4j.LoggerFactory.getLogger(HygieneController::class.java)

    @GetMapping("/api/v1/scans/{id}/hygiene")
    fun hygiene(@PathVariable id: UUID, http: HttpServletRequest): ResponseEntity<HygieneDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)

        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        val scan = hygiene.scan(tenantId, id)
        val state = when {
            !finished -> HygieneViewState.PENDING
            scan == null -> HygieneViewState.NOT_RECORDED
            !scan.fetched -> HygieneViewState.UNAVAILABLE
            else -> HygieneViewState.READY
        }
        val rows = if (state == HygieneViewState.READY) hygiene.seats(tenantId, id) else emptyList()
        val emails = if (rows.isEmpty()) emptyMap() else seats.emails(tenantId)
        // Settings audit spec §2: role names only with the gate on and the roles read on this scan.
        val roleNames = if (rows.isNotEmpty() && gates.securityReads(tenant)) {
            // Review fix 5: optional to the view; a failure reading the roles is "not read", never a failed page.
            runCatching { securityReads.roles(tenantId, id) }
                .onFailure { log.warn("roles could not be read for tenant {} scan {}: {}", tenantId, id, it.javaClass.name) }.getOrNull()
                ?.takeIf { it.read }?.let { r -> com.licencereclaim.security.RoleText.bySeat(r.rows, r.pathByUnit, tenant.timeZone) }
        } else null
        val fwdScan = forwarding.scan(tenantId, id)
        val fwdState = when {
            !finished -> HygieneViewState.PENDING
            fwdScan == null -> HygieneViewState.NOT_RECORDED
            !fwdScan.fetched -> HygieneViewState.UNAVAILABLE
            else -> HygieneViewState.READY
        }
        val forwardingView = com.licencereclaim.api.dto.ForwardingViewDto(
            state = fwdState,
            unavailableReason = fwdScan?.takeIf { !it.fetched }?.unavailableReason,
            windowStart = fwdScan?.windowStart,
            windowEnd = fwdScan?.windowEnd,
            events = if (fwdState == HygieneViewState.READY) {
                forwarding.rows(tenantId, id).map { com.licencereclaim.api.dto.ForwardingEventDto(it.actorEmail, it.destinationDomain, it.turnedOnAt) }
            } else {
                emptyList()
            },
        )
        return ResponseEntity.ok(
            HygieneDto(
                jobId = job.id,
                status = job.status,
                state = state,
                unavailableReason = scan?.takeIf { !it.fetched }?.unavailableReason,
                reportDate = scan?.reportDate,
                summary = if (state == HygieneViewState.READY) engine.summarise(rows) else null,
                seats = rows.map {
                    SeatHygieneDto(
                        seatId = it.seatId,
                        primaryEmail = emails[it.seatId] ?: "",
                        inReport = it.inReport,
                        twoSvEnrolled = it.twoSvEnrolled,
                        twoSvEnforced = it.twoSvEnforced,
                        adminRoles = it.adminRoles,
                        admin = it.admin,
                        authorizedApps = it.authorizedApps,
                        passwordStrength = it.passwordStrength,
                        passwordStrengthRaw = it.passwordStrengthRaw,
                        passwordLengthCompliant = it.passwordLengthCompliant,
                        lessSecureAppsAllowed = it.lessSecureAppsAllowed,
                        suspended = it.suspended,
                        archived = it.archived,
                        roleNames = roleNames?.let { names -> names[it.seatId].orEmpty() },
                    )
                }.sortedBy { it.primaryEmail },
                forwarding = forwardingView,
            ),
        )
    }
}

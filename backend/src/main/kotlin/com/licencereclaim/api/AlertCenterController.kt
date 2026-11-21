package com.licencereclaim.api

import com.licencereclaim.alertcenter.AlertCenterState
import com.licencereclaim.alertcenter.AlertCenterView
import com.licencereclaim.api.dto.AlertCenterDto
import com.licencereclaim.api.dto.AlertGroupDto
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.AlertCenterRead
import com.licencereclaim.google.AlertRead
import com.licencereclaim.persistence.AlertCenterRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Alert center spec §5.1: one scan's alert read, for Security. The Security screen's entitlement, as the token log: 401 without a
 * session, 404 for another tenant's scan, 409 on a FAILED one. Off for the tenant, `{state: OFF}` and nothing else (ruling 900).
 * Stored rows only; nothing here calls Google. Groups only for a READ or PARTIAL read: "no alerts" is said only for READ.
 */
@RestController
class AlertCenterController(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val repo: AlertCenterRepository,
    private val credentials: CredentialRepository,
    private val gates: FeatureGates,
    private val adminLogs: com.licencereclaim.persistence.AdminLogRepository,
) {
    @GetMapping("/api/v1/scans/{jobId}/alert-center")
    fun alertCenter(@PathVariable jobId: UUID, http: HttpServletRequest): ResponseEntity<AlertCenterDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, jobId) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        if (!gates.alertCenter(tenant)) return ResponseEntity.ok(AlertCenterDto(AlertCenterState.OFF))

        // Ruling 917: without the permission there is nothing to read, whatever the scan said: the offer comes first.
        if (!OAuthScopes.holds(credentials.grantedScopes(tenantId), OAuthScopes.ALERTS_READ)) {
            return ResponseEntity.ok(AlertCenterDto(AlertCenterState.OFFER, consoleUrl = AlertCenterRead.CONSOLE_URL))
        }
        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        if (!finished) return ResponseEntity.ok(AlertCenterDto(AlertCenterState.WAITING))
        val scan = repo.scan(tenantId, jobId)
        if (scan == null || (scan.read == AlertRead.UNREAD && scan.reason == AlertCenterRead.NOT_GRANTED)) {
            // Granted after this scan began (or this scan predates the feature): the next scan reads it (ruling 919).
            return ResponseEntity.ok(AlertCenterDto(AlertCenterState.NEXT_SCAN, consoleUrl = AlertCenterRead.CONSOLE_URL))
        }
        val zone = tenant.timeZone
        val window = scan.windowStart.atZone(zone).toLocalDate() to scan.windowEnd.atZone(zone).toLocalDate()
        val state = when (scan.read) {
            AlertRead.READ -> AlertCenterState.READ
            AlertRead.PARTIAL -> AlertCenterState.PARTIAL
            AlertRead.REFUSED -> AlertCenterState.REFUSED
            AlertRead.NOT_READABLE -> AlertCenterState.NOT_READABLE
            // Ruling 924: Google said the token may not read alerts, though Radar holds the permission.
            AlertRead.UNREAD -> if (scan.reason == AlertCenterRead.PERMISSION_DENIED) AlertCenterState.NOT_ALLOWED else AlertCenterState.UNREAD
        }
        if (state != AlertCenterState.READ && state != AlertCenterState.PARTIAL) {
            val withCode = state == AlertCenterState.REFUSED || state == AlertCenterState.NOT_ALLOWED
            return ResponseEntity.ok(
                AlertCenterDto(
                    state, window.first, window.second, reason = scan.reason?.takeIf { !withCode },
                    refusedReason = scan.refused?.takeIf { withCode }, consoleUrl = AlertCenterRead.CONSOLE_URL,
                ),
            )
        }
        val alerts = repo.alerts(tenantId, jobId)
        // Ruling 923: a row is marked as said elsewhere only when this scan's audit-log read reported its type.
        val readNames = adminLogs.scan(tenantId, jobId)?.takeIf { it.fetched }?.readEvents.orEmpty()
        val groups = AlertCenterView.groups(alerts, readNames).map { g ->
            AlertGroupDto(g.type, g.source, g.count, g.latestAt.atZone(zone).toLocalDate(), g.severity, g.open, g.closed, g.statusUnknown, g.overlap)
        }
        return ResponseEntity.ok(
            AlertCenterDto(
                state = state, windowStart = window.first, windowEnd = window.second, groups = groups, total = alerts.size,
                high = alerts.count { it.severity == "HIGH" },
                open = alerts.count { it.status == "NOT_STARTED" || it.status == "IN_PROGRESS" },
                partial = state == AlertCenterState.PARTIAL, reason = scan.reason?.takeIf { state == AlertCenterState.PARTIAL },
                consoleUrl = AlertCenterRead.CONSOLE_URL,
            ),
        )
    }
}

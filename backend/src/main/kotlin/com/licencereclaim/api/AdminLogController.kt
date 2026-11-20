package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.adminlog.AdminLogLabels
import com.licencereclaim.adminlog.AdminLogTimeline
import com.licencereclaim.api.dto.AdminLogDayDto
import com.licencereclaim.api.dto.AdminLogDto
import com.licencereclaim.api.dto.AdminLogEvidenceDto
import com.licencereclaim.api.dto.AdminLogRowDto
import com.licencereclaim.api.dto.HygieneViewState
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.TenantRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Spec 2026-11-19 (admin log) §2.3: the Security screen's timeline, same entitlement as the hygiene read beside it. */
@RestController
class AdminLogController(
    private val jobs: ScanJobRepository,
    private val tenants: TenantRepository,
    private val seats: SeatRepository,
    private val adminLogs: AdminLogRepository,
    private val evidence: EvidenceRepository,
    private val json: ObjectMapper,
) {
    @GetMapping("/api/v1/scans/{id}/admin-log")
    fun adminLog(@PathVariable id: UUID, @RequestParam(defaultValue = "false") full: Boolean, http: HttpServletRequest): ResponseEntity<AdminLogDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        // Ruling 402: Admin changes are the admin log's names only; Google's login warnings have their own view (spec 2026-11-20 §4.3).
        val scan = adminLogs.scan(tenantId, id)?.admin
        val state = when {
            !finished -> HygieneViewState.PENDING
            scan == null -> HygieneViewState.NOT_RECORDED
            scan.wholeLogUnread -> HygieneViewState.UNAVAILABLE
            else -> HygieneViewState.READY
        }
        val unreadNames = scan?.let { it.unreadEvents + it.notReadableEvents }.orEmpty()
        val unreadGroups = AdminLogGroup.entries.filter { g -> AdminLogEvents.namesIn(g).any { it in unreadNames } }
        if (state != HygieneViewState.READY || scan == null) {
            return ResponseEntity.ok(AdminLogDto(job.id, state, scan?.unavailableReason, scan?.windowEnd, full, unreadGroups, emptyList(), false))
        }
        val recent = scan.windowEnd.minus(RECENT)
        fun from(group: AdminLogGroup): Instant = scan.windowStart(group).let { if (full || it.isAfter(recent)) it else recent }
        val view = adminLogs.view(tenantId, scan, from(AdminLogGroup.ACCOUNTS), from(AdminLogGroup.SETTINGS))
        val timeline = AdminLogTimeline.build(view, AdminLogLabels(seats.emails(tenantId)), tenant.timeZone)
        val kept = evidence.endpointsLike(tenantId, id, EVIDENCE_PREFIX).map { it.removePrefix(EVIDENCE_PREFIX) }.toSet()
        val days = timeline.days.map { d ->
            AdminLogDayDto(d.date, d.rows.map { r ->
                AdminLogRowDto(r.at, r.at.atZone(tenant.timeZone).toLocalTime().format(HH_MM), r.group, r.eventNames, r.sentence, r.settings, r.automatic,
                    r.eventNames.firstOrNull { it in kept }?.let { "/api/v1/scans/$id/admin-log/evidence/$it" })
            })
        }
        return ResponseEntity.ok(AdminLogDto(job.id, state, null, scan.windowEnd, full, unreadGroups, days, timeline.truncated))
    }

    /** Ruling 218: this scan's own recorded responses for one name, already redacted when they were recorded. */
    @GetMapping("/api/v1/scans/{id}/admin-log/evidence/{eventName}")
    fun evidence(@PathVariable id: UUID, @PathVariable eventName: String, http: HttpServletRequest): ResponseEntity<List<AdminLogEvidenceDto>> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        if (eventName !in AdminLogEvents.ADMIN_NAMES) return ResponseEntity.notFound().build()
        jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(evidence.forEndpoint(tenantId, id, EVIDENCE_PREFIX + eventName).map {
            AdminLogEvidenceDto(it.fetchedAt, it.httpStatus, json.readTree(it.requestParams), json.readTree(it.responseBody))
        })
    }

    companion object {
        val RECENT: Duration = AdminLogTimeline.RECENT
        const val EVIDENCE_PREFIX = "activities.list admin "
        private val HH_MM: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
    }
}

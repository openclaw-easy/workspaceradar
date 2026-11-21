package com.licencereclaim.api

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.adminlog.AdminLogLabels
import com.licencereclaim.adminlog.AdminLogReader
import com.licencereclaim.adminlog.GoogleFlagged
import com.licencereclaim.adminlog.AdminLogTimeline
import com.licencereclaim.api.dto.AdminLogDayDto
import com.licencereclaim.api.dto.AdminLogDto
import com.licencereclaim.api.dto.AdminLogEvidenceDto
import com.licencereclaim.api.dto.AdminLogRowDto
import com.licencereclaim.api.dto.AdminLogSinceDto
import com.licencereclaim.api.dto.GoogleFlaggedSinceDto
import com.licencereclaim.api.dto.GoogleFlaggedDto
import com.licencereclaim.api.dto.GoogleFlaggedRowDto
import com.licencereclaim.api.dto.HygieneViewState
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogTargetKind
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
    private val adminLogReader: AdminLogReader,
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
            // Ruling 886: a scan whose own read failed still shows what the daily read found after it.
            val since = if (state == HygieneViewState.UNAVAILABLE) sinceScan(tenant, id) else null
            return ResponseEntity.ok(AdminLogDto(job.id, state, scan?.unavailableReason, scan?.windowEnd, full, unreadGroups, emptyList(), false, since))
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
        return ResponseEntity.ok(AdminLogDto(job.id, state, null, scan.windowEnd, full, unreadGroups, days, timeline.truncated, sinceScan(tenant, id)))
    }

    /** Admin-log poll spec §4.1: the daily read's rows after this scan, in the timeline's sentences, without evidence links. */
    private fun sinceScan(tenant: com.licencereclaim.persistence.Tenant, id: UUID): AdminLogSinceDto? {
        // Ruling 888: a stored read with nothing new is still shown ("nothing new since this scan"), so a check that ran reads apart
        // from one that never did. Only when none of the admin names was read is there no block.
        val since = adminLogReader.sinceScan(tenant.id, id)?.takeIf { !it.record.admin.wholeLogUnread } ?: return null
        val labels = AdminLogLabels(seats.emails(tenant.id), AdminLogLabels.MATCHED_NEXT_SCAN)
        val timeline = AdminLogTimeline.build(since.admin, labels, tenant.timeZone)
        val unread = since.record.admin.let { it.unreadEvents + it.notReadableEvents }
        val at = since.record.windowEnd.atZone(tenant.timeZone)
        return AdminLogSinceDto(
            since.record.windowEnd, at.toLocalDate(), at.toLocalTime().format(HH_MM),
            AdminLogGroup.entries.filter { g -> AdminLogEvents.namesIn(g).any { it in unread } },
            timeline.days.map { d ->
                AdminLogDayDto(d.date, d.rows.map { r ->
                    AdminLogRowDto(r.at, r.at.atZone(tenant.timeZone).toLocalTime().format(HH_MM), r.group, r.eventNames, r.sentence, r.settings, r.automatic, null)
                })
            },
            timeline.truncated, since.latestCheckFailed,
        )
    }

    /** Spec §4.1: Google's warnings the daily read found after this scan. */
    private fun flaggedSinceScan(tenant: com.licencereclaim.persistence.Tenant, id: UUID): GoogleFlaggedSinceDto? {
        val since = adminLogReader.sinceScan(tenant.id, id) ?: return null
        val login = since.record.login
        val incomplete = (login.unreadEvents + login.notReadableEvents).isNotEmpty()
        if (since.flagged.isEmpty() && !incomplete) return null
        val rows = flaggedRows(tenant, since.flagged)
        val at = since.record.windowEnd.atZone(tenant.timeZone)
        return GoogleFlaggedSinceDto(since.record.windowEnd, at.toLocalDate(), at.toLocalTime().format(HH_MM), incomplete, rows, since.latestCheckFailed)
    }

    private fun flaggedRows(tenant: com.licencereclaim.persistence.Tenant, events: List<com.licencereclaim.persistence.AdminLogEventRow>): List<GoogleFlaggedRowDto> {
        val emails = seats.emails(tenant.id)
        return events.mapNotNull { e ->
            val seat = e.targetSeatId?.takeIf { e.targetKind == AdminLogTargetKind.SEAT }
            val target = seat?.let(emails::get) ?: (e.details[AdminLogEvents.TARGET_EMAIL] as? String) ?: UNKNOWN_ACCOUNT
            GoogleFlagged.sentence(e.name, target)?.let { GoogleFlaggedRowDto(e.occurredAt, e.occurredAt.atZone(tenant.timeZone).toLocalDate(), e.name, it, seat) }
        }
    }

    /**
     * Spec 2026-11-20 §4.3: the scan's view of Google's account warnings, the last 30 days or `?months=6` (at most what Google
     * keeps and the read covered). Same entitlement as the Security screen; tenant-scoped like every read.
     */
    @GetMapping("/api/v1/scans/{id}/google-flagged")
    fun googleFlagged(@PathVariable id: UUID, @RequestParam(required = false) months: Int?, http: HttpServletRequest): ResponseEntity<GoogleFlaggedDto> {
        val tenantId = http.tenantId() ?: return ResponseEntity.status(401).build()
        val tenant = tenants.find(tenantId) ?: return ResponseEntity.status(401).build()
        if (months != null && months !in 1..MAX_FLAGGED_MONTHS) return ResponseEntity.badRequest().build()
        val job = jobs.find(tenantId, id) ?: return ResponseEntity.notFound().build()
        if (job.status == ScanStatus.FAILED) throw ScanFailedException(job.id, job.errorCode)
        val finished = job.status == ScanStatus.COMPLETE || job.status == ScanStatus.PARTIAL
        val shown = months ?: 1
        val scan = adminLogReader.flaggedScan(tenantId, id)
        val state = when {
            !finished -> HygieneViewState.PENDING
            scan == null -> HygieneViewState.NOT_RECORDED
            scan.wholeLogUnread -> HygieneViewState.UNAVAILABLE
            else -> HygieneViewState.READY
        }
        val incomplete = scan?.let { (it.unreadEvents + it.notReadableEvents).isNotEmpty() } ?: false
        if (state != HygieneViewState.READY || scan == null) {
            return ResponseEntity.ok(GoogleFlaggedDto(job.id, state, scan?.unavailableReason, shown, null, incomplete, emptyList()))
        }
        val windowStart = scan.windowStart(AdminLogGroup.GOOGLE_FLAGGED)
        val from = scan.windowEnd.minus(Duration.ofDays(DAYS_PER_MONTH * shown)).let { if (it.isBefore(windowStart)) windowStart else it }
        val rows = flaggedRows(tenant, adminLogReader.flaggedView(tenantId, scan, from))
        return ResponseEntity.ok(GoogleFlaggedDto(job.id, state, null, shown, from.atZone(tenant.timeZone).toLocalDate(), incomplete, rows, flaggedSinceScan(tenant, id)))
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
        /** Spec §4.3: "Show 6 months", what Google keeps of the sign-in log. */
        const val MAX_FLAGGED_MONTHS = 6
        private const val DAYS_PER_MONTH = 30L
        private const val UNKNOWN_ACCOUNT = "an account Radar has no record of"
        private val HH_MM: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
    }
}

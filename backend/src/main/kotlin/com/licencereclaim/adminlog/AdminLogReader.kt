package com.licencereclaim.adminlog

import com.licencereclaim.agent.BriefingAdminLog
import com.licencereclaim.agent.BriefingFlagged
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * The read side of the admin log for one scan: its view, and what is new on it. Everything else reads the log through here, and
 * through here sees the `admin` names only ([AdminLogScanRecord.admin], ruling 402): Google's login warnings are not admin changes.
 */
@Component
class AdminLogReader(private val repo: AdminLogRepository, private val jobs: ScanJobRepository) {

    fun scan(tenantId: UUID, jobId: UUID): AdminLogScanRecord? = repo.scan(tenantId, jobId)?.admin

    fun view(tenantId: UUID, jobId: UUID): List<AdminLogEventRow> = scan(tenantId, jobId)?.let { repo.view(tenantId, it) }.orEmpty()

    /** [scan]'s view, only the events matched to one of [seats]. */
    fun viewFor(tenantId: UUID, scan: AdminLogScanRecord, seats: Set<UUID>): List<AdminLogEventRow> = repo.view(tenantId, scan.admin, targetSeats = seats)

    fun newOn(tenantId: UUID, jobId: UUID): List<AdminLogEventRow> {
        val scan = scan(tenantId, jobId)?.takeIf { !it.wholeLogUnread } ?: return emptyList()
        return AdminLogNews.newOn(repo.view(tenantId, scan), scan, repo.earlierReads(tenantId, scan.windowEnd))
    }

    /** The briefing's admin-log facts for [job] (spec §2.2), from its read and the finished scans before it. */
    fun briefing(tenant: Tenant, job: ScanJob): BriefingAdminLog {
        val scan = scan(tenant.id, job.id) ?: return BriefingAdminLog.NONE
        val previous = jobs.previousFinished(tenant.id, job)
        val previousRead = previous?.let { scan(tenant.id, it.id) }?.let { !it.wholeLogUnread } ?: false
        if (scan.wholeLogUnread) return AdminLogNews.briefing(scan, emptyList(), emptyList(), tenant.timeZone, previousRead)
        val earlier = repo.earlierReads(tenant.id, scan.windowEnd)
        return AdminLogNews.briefing(scan, AdminLogNews.newOn(repo.view(tenant.id, scan), scan, earlier), earlier, tenant.timeZone, previousRead)
    }

    /**
     * Spec 2026-11-20 §4.2: Google's account warnings new on [job], from its read of the `login` names alone and the finished
     * scans before it. Nothing when none of them was read.
     */
    fun flagged(tenant: Tenant, job: ScanJob): BriefingFlagged {
        val scan = flaggedScan(tenant.id, job.id)?.takeIf { !it.wholeLogUnread } ?: return BriefingFlagged.NONE
        val earlier = repo.earlierReads(tenant.id, scan.windowEnd)
        return GoogleFlagged.briefing(scan, AdminLogNews.newOn(repo.view(tenant.id, scan), scan, earlier), earlier, tenant.timeZone)
    }

    /** The `login` partition of a scan's read (ruling 402): the only way to Google's warnings. */
    fun flaggedScan(tenantId: UUID, jobId: UUID): AdminLogScanRecord? = repo.scan(tenantId, jobId)?.login

    /** [scan]'s warnings from [from] on, newest first; with [seats], only those matched to one of them. */
    fun flaggedView(tenantId: UUID, scan: AdminLogScanRecord, from: Instant = scan.windowStart(AdminLogGroup.GOOGLE_FLAGGED), seats: Set<UUID>? = null): List<AdminLogEventRow> =
        repo.view(tenantId, scan, nonSettingsFrom = from, targetSeats = seats).filter { it.name in AdminLogEvents.LOGIN_NAMES }

    /**
     * Spec §2.5, §3.3: per seat, the latest grant new on this scan, and the latest deletion in its view; tenant-zone dates.
     * Both come only from events of names this scan read (the view and newOn hold nothing else), so an unread name gives no date.
     */
    fun findingDates(tenantId: UUID, jobId: UUID, zone: ZoneId): AdminLogFindingDates {
        fun latestBySeat(events: List<AdminLogEventRow>, names: Set<String>): Map<UUID, LocalDate> =
            events.filter { it.name in names && it.targetKind == AdminLogTargetKind.SEAT }
                .mapNotNull { e -> e.targetSeatId?.let { it to e.occurredAt } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, at) -> at.max().atZone(zone).toLocalDate() }
        return AdminLogFindingDates(latestBySeat(newOn(tenantId, jobId), AdminLogEvents.GRANTS), latestBySeat(view(tenantId, jobId), setOf("DELETE_USER")))
    }
}

/** What the agent's findings take from the admin log (spec §2.5, §3.3). */
data class AdminLogFindingDates(val grantedOn: Map<UUID, LocalDate>, val deletedOn: Map<UUID, LocalDate>)

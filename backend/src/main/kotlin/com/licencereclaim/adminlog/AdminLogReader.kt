package com.licencereclaim.adminlog

import com.licencereclaim.agent.BriefingAdminLog
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** The read side of the admin log for one scan: its view, and what is new on it. Everything else reads the log through here. */
@Component
class AdminLogReader(private val repo: AdminLogRepository, private val jobs: ScanJobRepository) {

    fun scan(tenantId: UUID, jobId: UUID): AdminLogScanRecord? = repo.scan(tenantId, jobId)

    fun view(tenantId: UUID, jobId: UUID): List<AdminLogEventRow> = repo.scan(tenantId, jobId)?.let { repo.view(tenantId, it) }.orEmpty()

    /** [scan]'s view, only the events matched to one of [seats]. */
    fun viewFor(tenantId: UUID, scan: AdminLogScanRecord, seats: Set<UUID>): List<AdminLogEventRow> = repo.view(tenantId, scan, targetSeats = seats)

    fun newOn(tenantId: UUID, jobId: UUID): List<AdminLogEventRow> {
        val scan = repo.scan(tenantId, jobId)?.takeIf { !it.wholeLogUnread } ?: return emptyList()
        return AdminLogNews.newOn(repo.view(tenantId, scan), scan, repo.earlierReads(tenantId, scan.windowEnd))
    }

    /** The briefing's admin-log facts for [job] (spec §2.2), from its read and the finished scans before it. */
    fun briefing(tenant: Tenant, job: ScanJob): BriefingAdminLog {
        val scan = repo.scan(tenant.id, job.id) ?: return BriefingAdminLog.NONE
        val started = job.startedAt
        val previous = jobs.finishedOldestFirst(tenant.id).lastOrNull { j ->
            val at = j.startedAt
            j.id != job.id && at != null && started != null && at.isBefore(started)
        }
        val previousRead = previous?.let { repo.scan(tenant.id, it.id) }?.let { !it.wholeLogUnread } ?: false
        if (scan.wholeLogUnread) return AdminLogNews.briefing(scan, emptyList(), emptyList(), tenant.timeZone, previousRead)
        val earlier = repo.earlierReads(tenant.id, scan.windowEnd)
        return AdminLogNews.briefing(scan, AdminLogNews.newOn(repo.view(tenant.id, scan), scan, earlier), earlier, tenant.timeZone, previousRead)
    }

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

package com.licencereclaim.adminlog

import com.licencereclaim.agent.BriefingAdminLog
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.util.UUID

/** The read side of the admin log for one scan: its view, and what is new on it. Everything else reads the log through here. */
@Component
class AdminLogReader(private val repo: AdminLogRepository, private val jobs: ScanJobRepository) {

    fun scan(tenantId: UUID, jobId: UUID): AdminLogScanRecord? = repo.scan(tenantId, jobId)

    fun view(tenantId: UUID, jobId: UUID): List<AdminLogEventRow> = repo.scan(tenantId, jobId)?.let { repo.view(tenantId, it) }.orEmpty()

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
}

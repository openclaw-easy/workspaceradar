package com.licencereclaim.adminlog

import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.ScanJobRepository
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
}

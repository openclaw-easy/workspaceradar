package com.licencereclaim.agent

import com.licencereclaim.config.FeatureGates
import com.licencereclaim.persistence.DriveSharingRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component

/**
 * Drive sharing spec (2026-11-21) §6.3: the briefing's Drive facts for one scan, from its stored `drive_sharing_scan` row only.
 * Off for the tenant ([FeatureGates.driveSharing]), none. A read that was not fetched says nothing new, and says that it was not
 * available only when the previous finished scan read it, so a domain whose edition never has the log is not told so weekly.
 */
@Component
class DriveBriefingReader(
    private val repo: DriveSharingRepository,
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
    private val gates: FeatureGates,
) {
    fun facts(tenant: Tenant, job: ScanJob): BriefingDrive {
        if (!gates.driveSharing(tenant)) return BriefingDrive.NONE
        val scan = repo.scan(tenant.id, job.id)
        if (scan == null || !scan.fetched) {
            val before = jobs.previousFinished(tenant.id, job)?.let { repo.scan(tenant.id, it.id) }
            return BriefingDrive(unreadWhole = before?.fetched == true)
        }
        val names = if (scan.news.notCovered.isEmpty()) emptyMap() else results.skuNames(tenant.id, job.id)
        return BriefingDrive.of(scan.news, scan.coverage, names, tenant.timeZone)
    }
}

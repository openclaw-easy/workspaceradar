package com.licencereclaim.agent

import com.licencereclaim.alertcenter.AlertCenterView
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.AlertRead
import com.licencereclaim.persistence.AlertCenterRepository
import com.licencereclaim.persistence.AlertRow
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component

/**
 * Alert center spec (2026-11-21) §5.2: the briefing's alert facts for one scan, from its stored rows only. Off for the tenant, none.
 * "New" is an alert id the previous read did not see (ruling 925); a first read, or one after a gap longer than the window, says
 * "in the 30 days before this scan" (ruling 926). Alerts another part says on this same scan are left out (ruling 923). A read that did not happen says it was not available only when the
 * previous finished scan read the alerts, so a domain that never granted the permission is not told so weekly.
 */
@Component
class AlertCenterBriefingReader(
    private val repo: AlertCenterRepository,
    private val gates: FeatureGates,
    private val adminLogs: com.licencereclaim.persistence.AdminLogRepository,
) {
    fun facts(tenant: Tenant, job: ScanJob): BriefingAlerts {
        if (!gates.alertCenter(tenant)) return BriefingAlerts.NONE
        val started = job.startedAt ?: return BriefingAlerts.NONE
        val scan = repo.scan(tenant.id, job.id)
        if (scan == null || !scan.fetched) {
            return BriefingAlerts(unreadWhole = repo.previousScanRead(tenant.id, job.id, started))
        }
        // Review M-2 (ruling 926): a previous read that ended before this window began says nothing about what is new in it.
        val previous = repo.previousRead(tenant.id, job.id, started)?.takeIf { !it.second.windowEnd.isBefore(scan.windowStart) }
            // Ruling 934 (re-review R-2): a previous read cut short that kept no alert saw nothing to compare with: a first look.
            ?.takeUnless { it.second.read == AlertRead.PARTIAL && repo.alertIds(tenant.id, it.first).isEmpty() }
        val isNew: (AlertRow) -> Boolean = if (previous == null) {
            { true }
        } else {
            // Ruling 925 (review M-3): new is an id the previous read did not see. A previous read cut short (newest first) saw
            // nothing older than its oldest alert, so an unseen alert older than that is not called new.
            val seen = repo.alertIds(tenant.id, previous.first)
            val oldestSeen = if (previous.second.read == AlertRead.PARTIAL) repo.alerts(tenant.id, previous.first).minOfOrNull { it.createdAt } else null
            { a -> a.alertId !in seen && (oldestSeen == null || a.createdAt.isAfter(oldestSeen)) }
        }
        val readNames = adminLogs.scan(tenant.id, job.id)?.takeIf { it.fetched }?.readEvents.orEmpty()
        val news = AlertCenterView.ownNews(repo.alerts(tenant.id, job.id), readNames, isNew)
        return BriefingAlerts(
            alerts = news.size,
            types = news.map { it.type to it.source }.toSet().size,
            high = news.count { it.severity == "HIGH" },
            since = previous?.second?.windowEnd?.atZone(tenant.timeZone)?.toLocalDate(),
            firstLook = previous == null,
            partial = scan.read == AlertRead.PARTIAL,
        )
    }
}

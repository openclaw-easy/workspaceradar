package com.licencereclaim.agent

import com.licencereclaim.alertcenter.AlertCenterView
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.AlertRead
import com.licencereclaim.persistence.AlertCenterRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component

/**
 * Alert center spec (2026-11-21) §5.2: the briefing's alert facts for one scan, from its stored rows only. Off for the tenant, none.
 * "New" is an alert created after the previous read's end (ruling 911); a first read says "in the 30 days before this scan". The
 * types another part already says are left out (ruling 910). A read that did not happen says it was not available only when the
 * previous finished scan read the alerts, so a domain that never granted the permission is not told so weekly.
 */
@Component
class AlertCenterBriefingReader(
    private val repo: AlertCenterRepository,
    private val gates: FeatureGates,
) {
    fun facts(tenant: Tenant, job: ScanJob): BriefingAlerts {
        if (!gates.alertCenter(tenant)) return BriefingAlerts.NONE
        val started = job.startedAt ?: return BriefingAlerts.NONE
        val scan = repo.scan(tenant.id, job.id)
        if (scan == null || !scan.fetched) {
            return BriefingAlerts(unreadWhole = repo.previousScanRead(tenant.id, job.id, started))
        }
        val since = repo.previousRead(tenant.id, job.id, started)
        val news = AlertCenterView.ownNews(repo.alerts(tenant.id, job.id), since)
        return BriefingAlerts(
            alerts = news.size,
            types = news.map { it.type to it.source }.toSet().size,
            high = news.count { it.severity == "HIGH" },
            since = since?.atZone(tenant.timeZone)?.toLocalDate(),
            firstLook = since == null,
            partial = scan.read == AlertRead.PARTIAL,
        )
    }
}

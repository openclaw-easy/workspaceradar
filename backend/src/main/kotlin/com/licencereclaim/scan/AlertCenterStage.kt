package com.licencereclaim.scan

import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.AlertCenterRead
import com.licencereclaim.google.AlertListing
import com.licencereclaim.google.AlertRead
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AlertCenterRepository
import com.licencereclaim.persistence.AlertCenterScanRecord
import com.licencereclaim.persistence.AlertRow
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Alert center spec (2026-11-21) §2, §7: Google's alerts, read after the token log and isolated like every optional stage
 * ([ScanOrchestrator] calls it in its own try/catch), so it can never fail a scan. It writes only its two tables: never a verdict,
 * a savings line, a finding or a price (Rules 2 and 3). Only `alerts.list` is called (ruling 902).
 *
 * Off for the tenant ([FeatureGates.alertCenter]), the stage is not entered: no request, no row (ruling 900). On, but `apps.alerts`
 * not on this scan's token ([scopesAtStart], ruling 919), it asks nothing and stores UNREAD `NOT_GRANTED`, so Security can offer the
 * grant instead of saying "no alerts". Its one log line holds the state, pages, counts and codes: never an alert's id, type or date.
 */
@Component
class AlertCenterStage(
    private val repo: AlertCenterRepository,
    private val gates: FeatureGates,
    private val credentials: CredentialRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun enabled(tenant: Tenant): Boolean = gates.alertCenter(tenant)

    /** Ruling 919 (the security reads' ruling 538): what this scan's token can carry, read before its first request; null when off. */
    fun scopesAtStart(tenant: Tenant): List<String>? = if (enabled(tenant)) credentials.grantedScopes(tenant.id) else null

    /** Whether `apps.alerts` was granted after [atStart]: this scan could not use it, so one more scan should. */
    fun grantedSince(tenant: Tenant, atStart: Collection<String>): Boolean =
        enabled(tenant) && !OAuthScopes.holds(atStart, OAuthScopes.ALERTS_READ) &&
            OAuthScopes.holds(credentials.grantedScopes(tenant.id), OAuthScopes.ALERTS_READ)

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, granted: Collection<String>? = null) {
        if (!enabled(tenant)) return
        val windowEnd = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val windowStart = windowStartOf(job, windowEnd)
        val held = granted ?: credentials.grantedScopes(tenant.id)
        val listing = if (OAuthScopes.holds(held, OAuthScopes.ALERTS_READ)) {
            client.getAlerts(windowStart, AlertCenterRead.BUDGET)
        } else {
            AlertListing.unavailable(AlertCenterRead.NOT_GRANTED)
        }
        // Only what was created inside the window counts: a server that ignored the filter must not widen it.
        val kept = if (listing.read == AlertRead.READ || listing.read == AlertRead.PARTIAL) {
            listing.alerts.filter { !it.createdAt.isBefore(windowStart) && !it.createdAt.isAfter(windowEnd.plusSeconds(60)) }
        } else emptyList()
        val record = AlertCenterScanRecord(
            read = listing.read, reason = listing.reason, refused = listing.refused, windowStart = windowStart, windowEnd = windowEnd,
            pages = listing.pages, alertsSeen = kept.size, deletedSkipped = listing.deletedSkipped,
        )
        repo.save(tenant.id, job.id, record, kept.map(AlertRow::of))
        log.info(
            "alert center for scan {} tenant {}: read={} reason={} refused={} pages={} alerts={} deletedSkipped={}",
            job.id, tenant.id, record.read, record.reason, record.refused, record.pages, record.alertsSeen, record.deletedSkipped,
        )
    }

    /** The read could not run (the stage threw): unknown on this scan, never "no alerts". Nothing with the gate off. */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        if (!enabled(tenant)) return
        val windowEnd = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        repo.save(
            tenant.id, job.id,
            AlertCenterScanRecord(AlertRead.UNREAD, reason, null, windowStartOf(job, windowEnd), windowEnd, 0, 0, 0),
            emptyList(),
        )
    }

    private fun windowStartOf(job: ScanJob, windowEnd: Instant): Instant =
        minOf(job.startedAt ?: windowEnd, windowEnd).truncatedTo(ChronoUnit.SECONDS).minus(WINDOW)

    companion object {
        private val log = LoggerFactory.getLogger(AlertCenterStage::class.java)
        val WINDOW: Duration = Duration.ofDays(AlertCenterRead.WINDOW_DAYS)
        const val STAGE_ERROR = "ALERT_CENTER_STAGE_ERROR"
    }
}

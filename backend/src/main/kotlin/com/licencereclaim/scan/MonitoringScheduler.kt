package com.licencereclaim.scan

import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.dormancy.DormancyEngine
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Builds the Google client a scheduled scan uses. An interface so tests can scan the fixture
 *  domain instead of Google. */
fun interface MonitoringClientFactory {
    fun clientFor(tenant: Tenant): (ScanJob) -> GoogleWorkspaceClient
}

@Component
class HttpMonitoringClientFactory(
    private val orchestrator: ScanOrchestrator,
    private val oauth: GoogleOAuthService,
    private val restClient: RestClient,
) : MonitoringClientFactory {
    override fun clientFor(tenant: Tenant) =
        orchestrator.httpClientFor(restClient, oauth.accessTokenSource(tenant.id), tenant.googleCustomerId)
}

/**
 * Continuous monitoring (docs/FEATURES.md, Batch 4 feature 2): rescans each connected tenant
 * once per [interval] with its stored refresh token, so the history has something to compare.
 *
 * Which tenants are due is [TenantRepository.dueForMonitoring]'s decision. Every start goes
 * through [ScanOrchestrator.startIfIdle], so a sweep that races an admin's click still never runs
 * two scans for one tenant. One tenant failing to start never stops the sweep for the rest.
 */
@Component
class MonitoringScheduler(
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val orchestrator: ScanOrchestrator,
    private val clients: MonitoringClientFactory,
    @Value("\${monitoring.interval:P7D}") private val interval: Duration,
    /** How soon a scan that failed for a reason unrelated to the grant is retried (D3). */
    @Value("\${monitoring.transient-retry:PT6H}") private val transientRetry: Duration,
    /** At most this many scans start per sweep (audit B12); the rest wait for the next hour. */
    @Value("\${monitoring.max-per-sweep:10}") private val maxPerSweep: Int,
    /** Monitoring pauses for a tenant no admin has opened for this long (retention decision). */
    @Value("\${monitoring.idle-pause:P90D}") private val idlePause: Duration,
    /** Weekly rescans are paid (billing spec §4.3); the agent's CHANGES emails stop with them. */
    private val entitlement: Entitlement = Entitlement.EVERYONE,
    /** The scan's date is Google's report day, as for an admin's scan, not the JVM's default zone. */
    private val calendar: BusinessCalendar = BusinessCalendar(),
) {
    private val log = LoggerFactory.getLogger(MonitoringScheduler::class.java)

    @Scheduled(fixedDelayString = "\${monitoring.sweep-interval-ms:3600000}", initialDelayString = "\${monitoring.sweep-interval-ms:3600000}")
    fun sweep() {
        runDue(Instant.now(), calendar.reportDay())
    }

    /** Starts a scheduled scan for every due, paid tenant; returns the tenants a scan was started for. */
    fun runDue(now: Instant, today: LocalDate): List<UUID> =
        tenants.dueForMonitoring(now.minus(interval), now.minus(transientRetry), now.minus(idlePause))
            .asSequence()
            .mapNotNull { tenantId -> tenants.find(tenantId) }
            // Filtered before the cap: a free tenant stays "due" for ever, so counted against the cap
            // it would take every sweep's places and starve the paid tenants behind it.
            .filter { tenant -> runCatching { entitlement.isPaid(tenant) }
                    .onFailure { log.warn("entitlement check for tenant {} failed; skipping it this sweep", tenant.id, it) }
                    .getOrDefault(false)
            }
            .take(maxPerSweep)
            .mapNotNull { tenant -> start(tenant, today) }
            .toList()

    private fun start(tenant: Tenant, today: LocalDate): UUID? =
        try {
            // Rescan with the threshold the admin last used, so consecutive scans compare.
            val threshold = jobs.latestFinished(tenant.id)?.thresholdDays ?: DormancyEngine.DEFAULT_THRESHOLD_DAYS
            when (orchestrator.startIfIdle(tenant.id, threshold, ScanTrigger.SCHEDULED, clients.clientFor(tenant), today)) {
                is ScanOrchestrator.StartOutcome.Started -> tenant.id
                is ScanOrchestrator.StartOutcome.Busy -> null
            }
        } catch (e: Exception) {
            log.warn("scheduled scan for tenant {} could not start", tenant.id, e)
            null
        }

    /**
     * Whether a scheduled scan of this tenant is running or would start at the next sweep. A paid tenant whose scan is
     * old for no lasting reason, such as a plan just renewed, is about to have a fresh one.
     */
    fun rescanIsComing(tenantId: UUID, now: Instant): Boolean =
        jobs.inFlight(tenantId) != null ||
            tenantId in tenants.dueForMonitoring(now.minus(interval), now.minus(transientRetry), now.minus(idlePause))

    /** When the next scheduled scan becomes due for a tenant whose latest scan started at [lastStartedAt]. */
    fun nextDueAfter(lastStartedAt: Instant): Instant = lastStartedAt.plus(interval)

    val intervalDays: Long get() = interval.toDays()
}

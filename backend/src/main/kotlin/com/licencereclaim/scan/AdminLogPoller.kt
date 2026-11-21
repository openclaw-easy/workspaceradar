package com.licencereclaim.scan

import com.licencereclaim.adminlog.AdminLogMatcher
import com.licencereclaim.adminlog.AdminLogNews
import com.licencereclaim.adminlog.AdminLogPollProperties
import com.licencereclaim.adminlog.AdminLogRows
import com.licencereclaim.agent.AdminAlertService
import com.licencereclaim.agent.RoutineClock
import com.licencereclaim.agent.RoutineScheduler
import com.licencereclaim.auth.GoogleOAuthService
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.billing.Entitlement
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogListing
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AdminLogPollRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.PollStoreOutcome
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The client the daily read uses for one tenant, recording under [baseJob]. An interface so tests read a fixture, not Google. */
fun interface AdminLogPollClientFactory {
    fun clientFor(tenant: Tenant, baseJob: ScanJob): GoogleWorkspaceClient
}

@Component
class HttpAdminLogPollClientFactory(
    private val orchestrator: ScanOrchestrator,
    private val oauth: GoogleOAuthService,
    private val restClient: RestClient,
) : AdminLogPollClientFactory {
    override fun clientFor(tenant: Tenant, baseJob: ScanJob): GoogleWorkspaceClient =
        orchestrator.pollClientFor(restClient, oauth.accessTokenSource(tenant.id), tenant.googleCustomerId, tenant.id, baseJob.id)
}

/** What one tenant's turn of [AdminLogPoller.runDue] did. */
enum class PollResult { NOT_DUE, CLAIMED_ELSEWHERE, STORED, DISCARDED, FAILED }

/**
 * Admin-log poll spec (2026-11-21) §2: once a tenant-local day, at or after 07:00, the admin and login logs from the latest
 * finished scan's start, stored insert-only under the tenant lock, then the same-day alert. Never a scan, never part of one:
 * it is skipped while one is in flight, and a read that races one is discarded (ruling 859). The day is claimed before any
 * request (ruling 854). One tenant's failure never stops the sweep (ruling 856).
 */
@Component
class AdminLogPoller(
    private val props: AdminLogPollProperties,
    private val tenants: TenantRepository,
    private val jobs: ScanJobRepository,
    private val credentials: CredentialRepository,
    private val seats: SeatRepository,
    private val polls: AdminLogPollRepository,
    private val clients: AdminLogPollClientFactory,
    private val alerts: AdminAlertService,
    private val entitlement: Entitlement = Entitlement.EVERYONE,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(AdminLogPoller::class.java)

    @Scheduled(fixedDelayString = "\${licencereclaim.admin-log-poll.sweep-interval-ms:900000}", initialDelayString = "\${licencereclaim.admin-log-poll.sweep-interval-ms:900000}")
    fun sweep() {
        runCatching { runDue(clock.instant()) }
            .onFailure { log.error("admin-log poll sweep failed: {} at {}", it.javaClass.simpleName, it.stackTrace.firstOrNull()) }
    }

    /** Reads every tenant due at [now], at most [AdminLogPollProperties.maxPerSweep]; returns each one's result. */
    fun runDue(now: Instant): Map<java.util.UUID, PollResult> {
        if (!props.enabled) return emptyMap()
        val out = linkedMapOf<java.util.UUID, PollResult>()
        val ids = polls.candidates(now.minus(IDLE_PAUSE), now.minus(RoutineScheduler.STALE_AFTER), ScanOrchestrator.AUTH_FAILED)
        for (id in ids) {
            if (out.count { it.value != PollResult.NOT_DUE } >= props.maxPerSweep) break
            val tenant = tenants.find(id) ?: continue
            out[id] = try {
                pollOne(tenant, now)
            } catch (e: Exception) {
                // Type and place only: a Postgres error repeats the values it was writing.
                log.warn("admin-log poll for tenant {} failed: {} at {}", id, e.javaClass.simpleName, e.stackTrace.firstOrNull())
                PollResult.FAILED
            }
        }
        return out
    }

    private fun pollOne(tenant: Tenant, now: Instant): PollResult {
        val local = now.atZone(tenant.timeZone)
        if (local.toLocalTime().isBefore(RoutineClock.SEND_FROM)) return PollResult.NOT_DUE
        val day = local.toLocalDate()
        if (polls.find(tenant.id)?.pollDate?.isBefore(day) == false) return PollResult.NOT_DUE
        if (OAuthScopes.AUDIT_READ !in credentials.grantedScopes(tenant.id)) return PollResult.NOT_DUE
        if (!entitlement.isPaid(tenant)) return PollResult.NOT_DUE
        if (jobs.inFlight(tenant.id) != null) return PollResult.NOT_DUE
        val base = jobs.latestFinished(tenant.id)?.takeIf { !RoutineScheduler.isStale(it, now) } ?: return PollResult.NOT_DUE
        if (!polls.claim(tenant.id, day, base.id, now)) return PollResult.CLAIMED_ELSEWHERE
        val outcome = try {
            read(tenant, base, day, now)
        } catch (e: Exception) {
            polls.markUnavailable(tenant.id, day, "POLL_ERROR")
            throw e
        }
        // The alert reads what is stored, whoever stored it (ruling 873): a read discarded for a scan still lets it run.
        alerts.maybeAlert(tenant, now, base.id)
        return if (outcome == PollStoreOutcome.STORED) PollResult.STORED else PollResult.DISCARDED
    }

    private fun read(tenant: Tenant, base: ScanJob, day: java.time.LocalDate, now: Instant): PollStoreOutcome {
        val windowEnd = now.truncatedTo(ChronoUnit.SECONDS)
        // Ruling 857: from the base scan's start, so the address guard sees every rename or deletion since its roster.
        val from = (base.startedAt ?: windowEnd).minus(AdminLogNews.LAG).truncatedTo(ChronoUnit.SECONDS)
        val listing = clients.clientFor(tenant, base).getAdminLogEvents(AdminLogGroup.entries.associateWith { from })
        val read = listing.readNames
        val events = listing.events.filter { it.name in read && !it.at.isBefore(from) }
        val roster = seats.emailsSeenSince(tenant.id, base.startedAt ?: windowEnd)
        val matcher = if (addressesStable(listing, events.map { it.name }.toSet())) AdminLogMatcher(roster, AdminLogMatcher.renamesOf(events)) else null
        val ownDomains = AdminLogRows.ownDomains(seats.emails(tenant.id).values, tenant.primaryDomain)
        val rows = events.map { AdminLogRows.row(it, matcher, base.id, windowEnd, ownDomains) }
        val record = AdminLogScanRecord(true, null, windowEnd, read, listing.unreadNames, listing.notReadableNames, 0)
        val outcome = polls.store(tenant.id, day, base.id, from, record, rows)
        log.info(
            "admin-log poll for tenant {}: {}, {} names read, {} unread, {} not readable, {} events, matched {}",
            tenant.id, outcome, read.size, listing.unreadNames.size, listing.notReadableNames.size, rows.size, matcher != null,
        )
        return outcome
    }

    companion object {
        /** The monitoring sweep's pause (`monitoring.idle-pause`): no daily read for a domain nobody has opened in 90 days. */
        val IDLE_PAUSE: Duration = Duration.ofDays(90)

        /** Ruling 860: the names whose events move or free an address; each must be read, and none may have happened. */
        val ADDRESS_CHANGES = setOf(AdminLogEvents.RENAME_USER, "DELETE_USER", "UNDELETE_USER")

        fun addressesStable(listing: AdminLogListing, seenNames: Set<String>): Boolean =
            ADDRESS_CHANGES.all { it in listing.readNames } && ADDRESS_CHANGES.none { it in seenNames }
    }
}

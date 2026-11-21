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
import com.licencereclaim.google.AdminLogEvent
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import jakarta.annotation.PreDestroy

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
enum class PollResult { NOT_DUE, CLAIMED_ELSEWHERE, STORED, DISCARDED, FAILED, ERROR }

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

    /**
     * Ruling 883: the reads run here, never on the scheduler thread every `@Scheduled` sweep shares (the email sender, the routine
     * and action sweeps, the reapers). One thread: the claim already makes each tenant's read once a day.
     */
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, THREAD_NAME).apply { isDaemon = true } }
    private val running = AtomicBoolean(false)
    @Volatile private var stopped = false

    @Scheduled(fixedDelayString = "\${licencereclaim.admin-log-poll.sweep-interval-ms:900000}", initialDelayString = "\${licencereclaim.admin-log-poll.sweep-interval-ms:900000}")
    fun sweep() {
        submitSweep()
    }

    /**
     * Hands one sweep to the poll's own thread and returns at once; false when the flag is off or a sweep is still running (the
     * next tick tries again).
     */
    fun submitSweep(): Boolean {
        if (!props.enabled || !running.compareAndSet(false, true)) return false
        try {
            executor.execute {
                try {
                    runDue(clock.instant())
                } catch (e: Exception) {
                    log.error("admin-log poll sweep failed: {} at {}", e.javaClass.simpleName, e.stackTrace.firstOrNull())
                } finally {
                    running.set(false)
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            running.set(false)
            return false
        }
        return true
    }

    /** A sweep handed to the poll's thread has not finished yet. */
    val sweeping: Boolean get() = running.get()

    @PreDestroy
    fun stop() {
        stopped = true
        executor.shutdownNow()
    }

    /**
     * Reads every tenant due at [now], at most [AdminLogPollProperties.maxPerSweep] claimed reads (ruling 885: a tenant that fails
     * before its claim does not use a place); returns each one's result.
     */
    fun runDue(now: Instant): Map<java.util.UUID, PollResult> {
        if (!props.enabled) return emptyMap()
        val out = linkedMapOf<java.util.UUID, PollResult>()
        val ids = polls.candidates(now.minus(IDLE_PAUSE), now.minus(RoutineScheduler.STALE_AFTER), ScanOrchestrator.AUTH_FAILED)
        for (id in ids) {
            // Ruling 898: on shutdown (or an interrupt) the sweep claims no further tenant, so no day is claimed and lost.
            if (stopped || Thread.currentThread().isInterrupted) break
            if (out.count { it.value in CLAIMED } >= props.maxPerSweep) break
            out[id] = try {
                val tenant = tenants.find(id) ?: continue
                pollOne(tenant, now)
            } catch (e: Exception) {
                // Type and place only: a Postgres error repeats the values it was writing.
                log.warn("admin-log poll for tenant {} failed before its claim: {} at {}", id, e.javaClass.simpleName, e.stackTrace.firstOrNull())
                PollResult.ERROR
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
            read(tenant, base, day)
        } catch (e: Exception) {
            polls.markUnavailable(tenant.id, day, "POLL_ERROR")
            log.warn("admin-log poll for tenant {} failed: {} at {}", tenant.id, e.javaClass.simpleName, e.stackTrace.firstOrNull())
            return PollResult.FAILED
        }
        // The alert reads what is stored, whoever stored it (ruling 873): a read discarded for a scan still lets it run. Its "now"
        // is this tenant's own, as the read's (ruling 879).
        runCatching { alerts.maybeAlert(tenant, clock.instant(), base.id) }
            .onFailure { log.warn("same-day alert for tenant {} failed: {} at {}", tenant.id, it.javaClass.simpleName, it.stackTrace.firstOrNull()) }
        return if (outcome == PollStoreOutcome.STORED) PollResult.STORED else PollResult.DISCARDED
    }

    private fun read(tenant: Tenant, base: ScanJob, day: java.time.LocalDate): PollStoreOutcome {
        // Ruling 879: the read's own time, taken after the claim and just before the requests, never the sweep's start: a later
        // tenant is read minutes after the sweep began, maybe after a Rescan of it finished.
        // Cut to the second as a scan's read is (ruling 897): a read in the same second as the base scan's is discarded by store.
        val windowEnd = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        // Ruling 857: from the base scan's start, so the address guard sees every rename or deletion since its roster.
        val from = (base.startedAt ?: windowEnd).minus(AdminLogNews.LAG).truncatedTo(ChronoUnit.SECONDS)
        val listing = clients.clientFor(tenant, base).getAdminLogEvents(AdminLogGroup.entries.associateWith { from })
        val read = listing.readNames
        val events = listing.events.filter { it.name in read && !it.at.isBefore(from) }
        val roster = seats.emailsSeenSince(tenant.id, base.startedAt ?: windowEnd)
        // Ruling 882: with the three names read, only the addresses a rename, deletion or undeletion touched go unmatched.
        val unsafe = unsafeAddresses(events)
        val matcher = if (ADDRESS_CHANGES.all { it in read }) AdminLogMatcher(roster, AdminLogMatcher.renamesOf(events), unsafe) else null
        val ownDomains = AdminLogRows.ownDomains(seats.emails(tenant.id).values, tenant.primaryDomain)
        val rows = events.map { e ->
            AdminLogRows.row(e, matcher, base.id, windowEnd, ownDomains)
                .copy(provisional = matcher == null || touchesUnsafe(e, unsafe) || unmatchedOwn(e, matcher, ownDomains))
        }
        val record = AdminLogScanRecord(true, null, windowEnd, read, listing.unreadNames, listing.notReadableNames, 0)
        val outcome = polls.store(tenant.id, day, base.id, from, record, rows)
        log.info(
            "admin-log poll for tenant {}: {}, {} names read, {} unread, {} not readable, {} events, matched {}, {} provisional",
            tenant.id, outcome, read.size, listing.unreadNames.size, listing.notReadableNames.size, rows.size, matcher != null, rows.count { it.provisional },
        )
        return outcome
    }

    companion object {
        /** The monitoring sweep's pause (`monitoring.idle-pause`): no daily read for a domain nobody has opened in 90 days. */
        val IDLE_PAUSE: Duration = Duration.ofDays(90)

        const val THREAD_NAME = "admin-log-poll"

        /** The results whose tenant was claimed: what the sweep's cap counts (ruling 885). */
        val CLAIMED = setOf(PollResult.STORED, PollResult.DISCARDED, PollResult.FAILED)

        /** Rulings 860, 882: the names whose events move or free an address; each must be read for any address to be matched. */
        val ADDRESS_CHANGES = setOf(AdminLogEvents.RENAME_USER, "DELETE_USER", "UNDELETE_USER")

        /** Ruling 882: every address a rename (old and new), a deletion or an undeletion in [events] touched, lower-cased. */
        fun unsafeAddresses(events: List<AdminLogEvent>): Set<String> =
            events.filter { it.name in ADDRESS_CHANGES }.flatMap { listOfNotNull(it.userEmail, it.renamedTo) }
                .map(AdminLogMatcher::normal).filter { it.isNotEmpty() }.toSet()

        /**
         * Ruling 896: an own-domain address the event names (actor, account, transfer destination) that the roster does not match,
         * such as an account created after the base scan: its row is provisional, so the next scan's read fills it in.
         */
        fun unmatchedOwn(e: AdminLogEvent, m: AdminLogMatcher, ownDomains: Set<String>): Boolean {
            val spec = AdminLogEvents.spec(e.name) ?: return false
            val named = listOfNotNull(
                e.actorEmail.takeIf { e.actorCallerType == null || e.actorCallerType == "USER" },
                e.userEmail.takeIf { spec.targeted },
                e.destinationUserEmail,
            )
            return named.any { a -> com.licencereclaim.google.AdminLogParameters.domainOf(a) in ownDomains && m.seatOf(a, e.at) == null }
        }

        /** The event names an address the daily read declines to match: its row is provisional (ruling 881). */
        fun touchesUnsafe(e: AdminLogEvent, unsafe: Set<String>): Boolean =
            listOfNotNull(e.actorEmail, e.userEmail, e.destinationUserEmail).any { AdminLogMatcher.normal(it) in unsafe }
    }
}

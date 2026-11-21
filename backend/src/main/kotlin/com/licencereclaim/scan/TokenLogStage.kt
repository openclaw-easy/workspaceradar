package com.licencereclaim.scan

import com.licencereclaim.config.FeatureGates
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.TokenLogEvents
import com.licencereclaim.google.TokenLogListing
import com.licencereclaim.google.TokenLogRead
import com.licencereclaim.google.TokenNameRead
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TokenLogRepository
import com.licencereclaim.persistence.TokenLogScanRecord
import com.licencereclaim.tokenlog.TokenLogAggregator
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Token log spec (2026-11-21) §6: the `token` audit-log read, isolated like every optional stage ([ScanOrchestrator] calls it in its
 * own try/catch), so it can never fail a scan. It writes only its two tables: never a verdict, a savings line or a price, and
 * nothing in dormancy, pricing or the totals reads what it stores (Rule 2).
 *
 * Off for the tenant ([FeatureGates.tokenLog]), the stage asks Google nothing and stores nothing, so a scan is exactly what it was
 * before (ruling 817). Its one log line holds names, states, counts and codes: never an address, an app name or a client ID.
 */
@Component
class TokenLogStage(
    private val repo: TokenLogRepository,
    private val gates: FeatureGates,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun enabled(tenant: Tenant): Boolean = gates.tokenLog(tenant)

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient) {
        if (!enabled(tenant)) return
        val windowEnd = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val windowStart = windowStartOf(job, windowEnd)
        val listing = client.getTokenLogEvents(windowStart, TokenLogRead.BUDGET)

        val readNames = listing.names(TokenNameRead.READ)
        val partialNames = listing.names(TokenNameRead.PARTIAL)
        val fetched = listing.refused == null && (readNames + partialNames).isNotEmpty()
        val events = if (fetched) listing.events.filter { it.name in readNames || it.name in partialNames } else emptyList()
        val aggregate = TokenLogAggregator.aggregate(events)
        val record = TokenLogScanRecord(
            fetched = fetched,
            unavailableReason = when {
                listing.refused != null -> "${TokenLogRead.REFUSED}:${listing.refused}"
                !fetched -> listing.reasonByName[TokenLogEvents.NAMES.first()] ?: TokenLogRead.UNREADABLE_RESPONSE
                else -> null
            },
            windowStart = windowStart, windowEnd = windowEnd,
            read = readNames, partial = partialNames,
            unread = listing.names(TokenNameRead.UNREAD) + (TokenLogEvents.NAMES - listing.readByName.keys),
            notReadable = listing.names(TokenNameRead.NOT_READABLE),
            eventsSeen = events.size,
            unattributedRequests = aggregate.unattributedByName[TokenLogEvents.REQUEST] ?: 0,
            unattributedGrants = aggregate.unattributedByName[TokenLogEvents.AUTHORIZE] ?: 0,
            unattributedRevokes = aggregate.unattributedByName[TokenLogEvents.REVOKE] ?: 0,
            moreApps = (aggregate.apps.size - TokenLogRepository.MAX_APPS).coerceAtLeast(0),
        )
        repo.save(tenant.id, job.id, record, aggregate.apps.take(TokenLogRepository.MAX_APPS))
        logRead(tenant, job, record, listing, aggregate.apps.size)
    }

    /** The read could not run (the stage threw): every name unknown on this scan, never "nobody asked". Nothing with the gate off. */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        if (!enabled(tenant)) return
        val windowEnd = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        repo.save(
            tenant.id, job.id,
            TokenLogScanRecord(
                fetched = false, unavailableReason = reason, windowStart = windowStartOf(job, windowEnd), windowEnd = windowEnd,
                read = emptySet(), partial = emptySet(), unread = TokenLogEvents.NAMES.toSet(), notReadable = emptySet(),
                eventsSeen = 0, unattributedRequests = 0, unattributedGrants = 0, unattributedRevokes = 0, moreApps = 0,
            ),
            emptyList(),
        )
    }

    /** Spec §2: the scan's start minus 30 days, never after the read's end. */
    private fun windowStartOf(job: ScanJob, windowEnd: Instant): Instant =
        minOf(job.startedAt ?: windowEnd, windowEnd).truncatedTo(ChronoUnit.SECONDS).minus(WINDOW)

    /** Spec §4: one line, names, states, pages, counts and codes. */
    private fun logRead(tenant: Tenant, job: ScanJob, record: TokenLogScanRecord, listing: TokenLogListing, apps: Int) {
        val counted = listing.events.groupingBy { it.name }.eachCount()
        val names = TokenLogEvents.NAMES.joinToString(", ") { name ->
            val state = listing.readByName[name] ?: TokenNameRead.UNREAD
            val reason = listing.reasonByName[name]?.let { " $it" } ?: ""
            "$name=$state/${listing.pagesByName[name] ?: 0}p/${counted[name] ?: 0}$reason"
        }
        log.info(
            "token log for scan {} tenant {}: fetched={} reason={} names [{}]; apps={} unattributed={}",
            job.id, tenant.id, record.fetched, record.unavailableReason, names, apps, record.unattributedEvents,
        )
    }

    companion object {
        private val log = LoggerFactory.getLogger(TokenLogStage::class.java)
        val WINDOW: Duration = Duration.ofDays(TokenLogRead.WINDOW_DAYS)
        const val STAGE_ERROR = "TOKEN_LOG_STAGE_ERROR"
    }
}

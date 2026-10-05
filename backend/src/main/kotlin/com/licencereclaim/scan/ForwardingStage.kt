package com.licencereclaim.scan

import com.licencereclaim.google.ForwardingEvent
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.ForwardingRepository
import com.licencereclaim.persistence.ForwardingRow
import com.licencereclaim.persistence.ForwardingScanRecord
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Mail forwarded outside the domain (docs/FEATURES.md, feature 14): one read of the login audit
 * log over the last [WINDOW] -- about as far back as Google keeps login events. Like
 * [HygieneStage] it runs inside its own try/catch in [ScanOrchestrator], so it can never fail a
 * scan, and "could not check" is recorded as such, never as "nobody forwards".
 */
@Component
class ForwardingStage(private val repo: ForwardingRepository) {

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, today: LocalDate) {
        val end = today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        val start = end.minus(WINDOW)
        val activity = client.getMailForwardingEvents(start, end)
        repo.save(
            tenant.id, job.id,
            ForwardingScanRecord(activity.fetched, activity.unavailableReason, activity.windowStart, activity.windowEnd),
            if (activity.fetched) latestPerUserAndDomain(activity.events) else emptyList(),
        )
    }

    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String, today: LocalDate) {
        val end = today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        repo.save(tenant.id, job.id, ForwardingScanRecord(false, reason, end.minus(WINDOW), end), emptyList())
    }

    companion object {
        val WINDOW: Duration = Duration.ofDays(180)

        /** One row per user and outside domain: the latest time they turned forwarding on to it. */
        fun latestPerUserAndDomain(events: List<ForwardingEvent>): List<ForwardingRow> =
            events.groupBy { it.actorEmail to it.destinationDomain }
                .map { (key, es) -> ForwardingRow(key.first, key.second, es.maxOf { it.at }) }
                .sortedWith(compareByDescending<ForwardingRow> { it.turnedOnAt }.thenBy { it.actorEmail })
    }
}

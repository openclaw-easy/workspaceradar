package com.licencereclaim.scan

import com.licencereclaim.adminlog.AdminLogMatcher
import com.licencereclaim.adminlog.AdminLogRows
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AdminLogRepository
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Spec 2026-11-19 (admin log) §1.7: the `admin` audit-log read, after [AddOnStage] and isolated like it, so it can never fail a
 * scan. It reads the `seat` rows and writes only its two tables; it never writes a verdict, a savings line or a price, and
 * nothing in the dormancy engine reads what it stores (Rule 2). Every scan reads the whole window again (§1.2).
 */
@Component
class AdminLogStage(
    private val repo: AdminLogRepository,
    private val seats: SeatRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient) {
        val windowEnd = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val listing = client.getAdminLogEvents(AdminLogGroup.entries.associateWith { windowEnd.minus(it.window) })
        val read = listing.readNames
        val events = listing.events.filter { it.name in read }
        val emails = seats.emails(tenant.id)
        // Ruling 243: without the renames an address may be one a later account took over; no address is matched to a seat.
        val matcher = if (AdminLogEvents.RENAME_USER in read) AdminLogMatcher(emails, AdminLogMatcher.renamesOf(events)) else null
        // Ruling 456: the domains the tenant's own accounts live in, so a Google warning keeps only an own-domain address.
        val ownDomains = AdminLogRows.ownDomains(emails.values, tenant.primaryDomain)
        // Ruling 899: a scan that matched nobody says so, so it never spends the one repair of a daily read's provisional row.
        val rows = events.map { AdminLogRows.row(it, matcher, job.id, windowEnd, ownDomains).copy(provisional = matcher == null) }
        // Ruling 244: counted over what this scan's view shows (AdminLogRepository.view), once per event. Ruling 443: of the admin
        // names only, since the leaver checklist reads it and a login warning is never an admin change (ruling 402).
        val unmatched = rows.distinctBy { it.key }.filter { it.name in AdminLogEvents.ADMIN_NAMES }.count {
            it.targetKind == AdminLogTargetKind.UNMATCHED && !it.occurredAt.isAfter(windowEnd) && it.occurredAt.isAfter(windowEnd.minus(it.group.window))
        }
        repo.save(
            tenant.id, job.id,
            AdminLogScanRecord(true, null, windowEnd, read, listing.unreadNames, listing.notReadableNames, unmatched),
            rows,
        )
    }

    /** The read could not run: the whole log unknown on this scan, never "no changes". */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        repo.save(
            tenant.id, job.id,
            AdminLogScanRecord(false, reason, clock.instant().truncatedTo(ChronoUnit.SECONDS), emptySet(), AdminLogEvents.NAMES.toSet(), emptySet(), 0),
            emptyList(),
        )
    }

    companion object {
        /** Ruling 456: where a `GOOGLE_FLAGGED` row keeps its target's own-domain address. */
        const val TARGET_EMAIL = AdminLogEvents.TARGET_EMAIL
    }
}

package com.licencereclaim.scan

import com.licencereclaim.adminlog.AdminLogMatcher
import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogParameters
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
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
import java.util.UUID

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
        // Ruling 243: without the renames an address may be one a later account took over; no address is matched to a seat.
        val matcher = if (AdminLogEvents.RENAME_USER in read) AdminLogMatcher(seats.emails(tenant.id), AdminLogMatcher.renamesOf(events)) else null
        val rows = events.map { row(it, matcher, job.id, windowEnd) }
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

    /** [m] null: the renames are unknown on this read, so every address is unknown (ruling 243). */
    private fun row(e: AdminLogEvent, m: AdminLogMatcher?, jobId: UUID, windowEnd: Instant): AdminLogEventRow {
        val spec = AdminLogEvents.spec(e.name)!!
        val actorSeat = m?.seatOf(e.actorEmail, e.at)
        val outsideDomain = AdminLogParameters.domainOf(e.actorEmail)
        val actorKind = when {
            e.actorCallerType != null && e.actorCallerType != "USER" -> AdminLogActorKind.SYSTEM
            e.actorEmail == null || m == null -> AdminLogActorKind.UNKNOWN
            actorSeat != null -> AdminLogActorKind.SEAT
            outsideDomain != null -> AdminLogActorKind.OUTSIDE
            else -> AdminLogActorKind.UNKNOWN
        }
        val targetSeat = if (spec.targeted) m?.seatOf(e.userEmail, e.at) else null
        val targetKind = when {
            !spec.targeted -> AdminLogTargetKind.NONE
            targetSeat != null -> AdminLogTargetKind.SEAT
            else -> AdminLogTargetKind.UNMATCHED
        }
        val details = if (e.name == "CREATE_DATA_TRANSFER_REQUEST") e.details + destination(e, m) else e.details
        return AdminLogEventRow(
            e.key, e.name, e.group, e.at, actorKind, actorSeat.takeIf { actorKind == AdminLogActorKind.SEAT },
            outsideDomain.takeIf { actorKind == AdminLogActorKind.OUTSIDE }, targetKind, targetSeat, details, jobId, windowEnd,
        )
    }

    /** A transfer's destination by seat id, or only its domain when it is no seat (spec §1.4). */
    private fun destination(e: AdminLogEvent, m: AdminLogMatcher?): Map<String, Any> {
        val address = e.destinationUserEmail ?: return emptyMap()
        m?.seatOf(address, e.at)?.let { return mapOf("destinationSeatId" to it.toString()) }
        return AdminLogParameters.domainOf(address)?.let { mapOf("destinationDomain" to it) }.orEmpty()
    }
}

package com.licencereclaim.adminlog

import com.licencereclaim.google.AdminLogEvent
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.google.AdminLogGroup
import com.licencereclaim.google.AdminLogParameters
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogTargetKind
import java.time.Instant
import java.util.UUID

/**
 * Spec 2026-11-19 (admin log) §1.4: one Google event as Radar stores it. Shared by the scan's [com.licencereclaim.scan.AdminLogStage]
 * and the daily read ([com.licencereclaim.scan.AdminLogPoller], admin-log poll spec 2026-11-21 §2.4), so both store an event alike. Pure.
 */
object AdminLogRows {
    /** Ruling 456: where a `GOOGLE_FLAGGED` row keeps its target's own-domain address. */
    const val TARGET_EMAIL = AdminLogEvents.TARGET_EMAIL
    private const val MAX_ADDRESS = 320

    /**
     * [m] null: the addresses are unknown on this read (ruling 243, and ruling 860 for the daily read), so nobody is matched.
     * [jobId] and [firstSeenAt] are the row's `first_scan_job_id` and `first_seen_at`.
     */
    fun row(e: AdminLogEvent, m: AdminLogMatcher?, jobId: UUID, firstSeenAt: Instant, ownDomains: Set<String>): AdminLogEventRow {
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
        val details = when {
            e.name == "CREATE_DATA_TRANSFER_REQUEST" -> e.details + destination(e, m)
            // Ruling 456: the flagged view counts an unmatched target once per address, so a Google warning keeps the account's
            // own address (the customer's own account, as the evidence already keeps it); never an outside one.
            e.group == AdminLogGroup.GOOGLE_FLAGGED -> e.details + flaggedTarget(e, ownDomains)
            else -> e.details
        }
        return AdminLogEventRow(
            e.key, e.name, e.group, e.at, actorKind, actorSeat.takeIf { actorKind == AdminLogActorKind.SEAT },
            outsideDomain.takeIf { actorKind == AdminLogActorKind.OUTSIDE }, targetKind, targetSeat, details, jobId, firstSeenAt,
        )
    }

    /** Ruling 456: the domains the tenant's own accounts live in, so a Google warning keeps only an own-domain address. */
    fun ownDomains(emails: Collection<String>, primaryDomain: String): Set<String> =
        (emails.mapNotNull(AdminLogParameters::domainOf) + primaryDomain.trim().lowercase()).toSet()

    private fun flaggedTarget(e: AdminLogEvent, ownDomains: Set<String>): Map<String, Any> {
        val address = e.userEmail?.trim()?.lowercase()?.takeIf { it.length <= MAX_ADDRESS } ?: return emptyMap()
        return if (AdminLogParameters.domainOf(address) in ownDomains) mapOf(TARGET_EMAIL to address) else emptyMap()
    }

    /** A transfer's destination by seat id, or only its domain when it is no seat (spec §1.4). */
    private fun destination(e: AdminLogEvent, m: AdminLogMatcher?): Map<String, Any> {
        val address = e.destinationUserEmail ?: return emptyMap()
        m?.seatOf(address, e.at)?.let { return mapOf("destinationSeatId" to it.toString()) }
        return AdminLogParameters.domainOf(address)?.let { mapOf("destinationDomain" to it) }.orEmpty()
    }
}

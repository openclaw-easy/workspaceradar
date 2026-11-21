package com.licencereclaim.drive

import com.licencereclaim.google.DriveLogEvents
import com.licencereclaim.google.DriveSharingRead
import com.licencereclaim.persistence.DriveOwnerRow
import com.licencereclaim.persistence.DriveSharingScanRecord
import com.licencereclaim.persistence.SkuCoverage
import java.util.UUID

/** Drive sharing spec §3.1, §5: what Security's section shows for one scan. OFF: the gate is off; WAITING: the scan is not finished. */
enum class DriveSharingState { READ, PARTIAL, REFUSED, UNREAD, OFF, WAITING }

/**
 * Drive sharing spec §3.1, §3.3, §5: the one reading of a stored Drive read, shared by Security's endpoint and Ask Radar so the two
 * can never disagree. Pure: no clock, no I/O, no Spring. Words for what could not be read, never Google's event names.
 */
object DriveSharingView {
    /**
     * The scan's state. A finished scan with no Drive row (it ran before the gate was on, or the stage could not record) is UNREAD:
     * nothing was read, and nothing is claimed (ruling 717). Not fetched with a `REFUSED:` reason is REFUSED, else UNREAD; fetched
     * with every name read in full is READ, else PARTIAL.
     */
    fun state(scan: DriveSharingScanRecord?, finished: Boolean, enabled: Boolean): DriveSharingState = when {
        !enabled -> DriveSharingState.OFF
        !finished -> DriveSharingState.WAITING
        scan == null -> DriveSharingState.UNREAD
        !scan.fetched -> if (scan.unavailableReason?.startsWith("${DriveSharingRead.REFUSED}:") == true) DriveSharingState.REFUSED else DriveSharingState.UNREAD
        scan.read.containsAll(DriveLogEvents.NAMES) -> DriveSharingState.READ
        else -> DriveSharingState.PARTIAL
    }

    /** Google's status and reason code for a refused read, "403 forbidden" from `REFUSED:HTTP_403:forbidden`; null otherwise. */
    fun refusedReason(scan: DriveSharingScanRecord?): String? {
        val code = scan?.unavailableReason?.takeIf { !scan.fetched }?.removePrefix("${DriveSharingRead.REFUSED}:")?.takeIf { it != scan.unavailableReason } ?: return null
        val status = code.substringBefore(':').removePrefix("HTTP_")
        val reason = code.substringAfter(':', "").takeIf { it.isNotBlank() }
        return listOfNotNull(status.takeIf { it.isNotBlank() }, reason).joinToString(" ").ifBlank { null }
    }

    /** Spec §3.3: each name's kind of sharing, in words. */
    private val WORDS: Map<String, String> = mapOf(
        DriveLogEvents.PUBLISH to "publishing to the web",
        DriveLogEvents.MEMBERSHIP to "shared drive members",
        DriveLogEvents.VISIBILITY to "link sharing",
        DriveLogEvents.ACCESS_SCOPE to "link sharing",
        DriveLogEvents.USER_ACCESS to "sharing with people outside your domain",
        DriveLogEvents.VISIBILITY_HR to "changes through folders",
        DriveLogEvents.ACCESS_SCOPE_HR to "changes through folders",
        DriveLogEvents.USER_ACCESS_HR to "changes through folders",
    )

    /** What a PARTIAL read could not finish, in words, each once, in the read's order. Empty for a full read. */
    fun partialKinds(scan: DriveSharingScanRecord?): List<String> =
        if (scan == null || !scan.fetched) emptyList() else DriveLogEvents.NAMES.filter { it !in scan.read }.map { WORDS.getValue(it) }.distinct()

    /** The names of the SKUs whose accounts the log did not cover, SILENT ones; [unchecked] the UNREAD ones. Sorted. */
    fun notCovered(scan: DriveSharingScanRecord?, skuNames: Map<String, String>): List<String> = names(scan, skuNames, SkuCoverage.SILENT)

    fun unchecked(scan: DriveSharingScanRecord?, skuNames: Map<String, String>): List<String> = names(scan, skuNames, SkuCoverage.UNREAD)

    /** Spec §3.4: the SKUs nobody on whom used Drive in the window, so "none seen" is said with that reason (ruling 725). */
    fun noSignal(scan: DriveSharingScanRecord?, skuNames: Map<String, String>): List<String> = names(scan, skuNames, SkuCoverage.NO_SIGNAL)

    /** Final review 10 (ruling 753): roster accounts no coverage entry speaks for; above zero, no tenant-wide "none". */
    fun uncovered(scan: DriveSharingScanRecord?): Int = if (scan == null || !scan.fetched) 0 else scan.uncoveredSeats.coerceAtLeast(0)

    private fun names(scan: DriveSharingScanRecord?, skuNames: Map<String, String>, state: SkuCoverage): List<String> =
        if (scan == null || !scan.fetched) emptyList() else scan.coverage.filterValues { it == state }.keys.map { skuNames[it] ?: it }.distinct().sorted()

    /** Files open to anyone as the row's columns count them: the first ordering key (spec §5). */
    fun exposed(r: DriveOwnerRow): Int = r.publicFiles + r.publishedFiles + r.linkFiles

    /** Spec §5: the most exposed first (public + published + link, then outside), then by address; rows without one last. */
    fun ordered(rows: List<DriveOwnerRow>, emails: Map<UUID, String>): List<DriveOwnerRow> =
        rows.sortedWith(
            compareByDescending<DriveOwnerRow> { exposed(it) }.thenByDescending { it.outsideFiles }.thenByDescending { it.outsideMembers }
                .thenBy { r -> r.seatId?.let(emails::get)?.lowercase() ?: "￿" }.thenBy { it.kind }.thenBy { it.seatId?.toString() ?: "" },
        )

    /** Spec §5: `gmail.com` and `googlemail.com` are people's own Google accounts, not a company. */
    val PERSONAL_DOMAINS = setOf("gmail.com", "googlemail.com")
}

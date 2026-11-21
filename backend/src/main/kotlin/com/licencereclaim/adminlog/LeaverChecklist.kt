package com.licencereclaim.adminlog

import com.licencereclaim.agent.ProposalRules
import com.licencereclaim.agent.ProposalText
import com.licencereclaim.agent.StorageCheck
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import com.licencereclaim.savings.SavingsLabels
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

enum class LeaverKind { SUSPENDED, GONE }
enum class StepStatus { SEEN, NOT_SEEN, UNKNOWN, INFO }
enum class LeaverStep { SUSPENDED, DELETED, DATA_TRANSFER, MAIL, APP_ACCESS, STORAGE, RESTORE_WINDOW, MAIL_ACCESS, NOT_VISIBLE }

data class ChecklistLink(val label: String, val url: String)
data class ChecklistStep(val step: LeaverStep, val title: String, val status: StepStatus, val lines: List<String>, val links: List<ChecklistLink> = emptyList())
data class LeaverSummary(val seen: Int, val total: Int, val unknown: Int, val logRead: Boolean)

/**
 * [suspendedOn]: for a suspended leaver, the day (in the tenant's zone) of the latest `SUSPEND_USER` the scan's view shows for
 * the seat, the date its Suspended step says; null when the log does not show one (scheduled actions spec §2, ruling 607).
 */
data class LeaverEntry(val seatId: UUID, val kind: LeaverKind, val steps: List<ChecklistStep>, val logRead: Boolean, val suspendedOn: LocalDate? = null) {
    /** Ruling 221: the four steps the admin log can show ("{k} of 4"). */
    val summary: LeaverSummary get() {
        val counted = steps.filter { it.step in LeaverChecklist.LOG_STEPS }
        return LeaverSummary(counted.count { it.status == StepStatus.SEEN }, counted.size, counted.count { it.status == StepStatus.UNKNOWN }, logRead)
    }
}

/** Feature 14's forwarding row for the seat, when that read ran. */
data class ForwardingFact(val destinationDomain: String, val turnedOnAt: Instant)

/** One leaver's facts on one scan: the scan's view (only events matched to this seat count), its storage and its forwarding. */
data class LeaverInput(
    val seatId: UUID,
    val kind: LeaverKind,
    val events: List<AdminLogEventRow>,
    val goneAfter: LocalDate?,
    val usedMb: Long?,
    val storageReportDate: LocalDate?,
    val forwarding: ForwardingFact?,
    /** Spec 2026-11-20 §4.3: Google's `account_disabled_*` warnings in the scan's view (only those matched to this seat count). */
    val googleDisabled: List<AdminLogEventRow> = emptyList(),
    /**
     * Mobile devices review M-3 (ruling 1032): what this scan's device read saw for the seat, only when the read is on and was made
     * (READ or PARTIAL); null otherwise, and the checklist then says devices are not in what Radar reads, as before.
     */
    val devices: LeaverDevices? = null,
)

/** [notWiped]: the seat's devices of known status not wiped or being wiped; [atLeast]: the read stopped early. */
data class LeaverDevices(val notWiped: Int, val atLeast: Boolean)

/**
 * Spec 2026-11-19 (admin log) §3.2: each offboarding step Seen (with its date), Not seen (saying what the log cannot see), or
 * Unknown. Computed when asked, never stored, so it cannot go stale. Pure. A seen event is seen whatever else is unread, and
 * an event Google or an automated process logged counts (ruling 231: a step done automatically is done). "Not seen" is said
 * only when this scan read the step's names and `RENAME_USER` over a window that covers the period it names.
 */
object LeaverChecklist {
    /** Each leaver shows four of these: Suspended or Deleted, then transfer, mail and app access. */
    val LOG_STEPS = setOf(LeaverStep.SUSPENDED, LeaverStep.DELETED, LeaverStep.DATA_TRANSFER, LeaverStep.MAIL, LeaverStep.APP_ACCESS)
    const val UNKNOWN_LINE = "Could not check on this scan."
    const val NOT_VISIBLE_LINE = "Groups, devices, Gmail delegates and files shared with others are not in what Radar reads. Check them in the Admin console:"

    /** Ruling 1032: the same with the device read made; devices are on Security, and the rest is still the console's. */
    const val NOT_VISIBLE_DEVICES_READ_LINE =
        "Groups, Gmail delegates and files shared with others are not in what Radar reads. Phones and tablets are on the Security screen. Check the rest in the Admin console:"

    /** Ruling 1032: only a positive claim; no device is never said as "none" (an empty list is not proof, ruling 1008). */
    fun devicesLine(d: LeaverDevices): String? = d.notWiped.takeIf { it > 0 }?.let { n ->
        "Google ${if (d.atLeast) "lists at least" else "lists"} $n ${if (n == 1) "phone or tablet" else "phones or tablets"} for this account that ${if (n == 1) "was" else "were"} not wiped."
    }
    private val ROUTING = setOf("MAIL_ROUTING_DESTINATION_ADDED", "MAIL_ROUTING_DESTINATION_REMOVED")

    fun build(input: LeaverInput, scan: AdminLogScanRecord?, labels: AdminLogLabels, zone: ZoneId, today: LocalDate): LeaverEntry {
        fun day(i: Instant): String = i.atZone(zone).toLocalDate().format(SavingsLabels.longDate)
        // Never an unmatched row, nor one whose seat is gone (ruling 243, T3): only this seat's own events.
        val events = input.events.filter { it.targetKind == AdminLogTargetKind.SEAT && it.targetSeatId == input.seatId }
        val logRead = scan != null && !scan.wholeLogUnread
        fun unknown(names: Set<String>): Boolean = scan == null || scan.wholeLogUnread || !scan.readEvents.containsAll(names) ||
            AdminLogEvents.RENAME_USER !in scan.readEvents || (scan.unmatchedTargets > 0 && events.isEmpty())
        // W: where the read of every one of [names] begins (rulings 255, 269), shared with Ask Radar's MAIL_ACCESS (ruling 286).
        fun since(names: Set<String>): String = scan?.readSince(names, zone, today)?.format(SavingsLabels.longDate).orEmpty()
        fun latest(names: Set<String>, keep: (AdminLogEventRow) -> Boolean = { true }): AdminLogEventRow? =
            events.filter { it.name in names && keep(it) }.maxByOrNull { it.occurredAt }
        fun logStep(
            step: LeaverStep, title: String, names: Set<String>, seen: (AdminLogEventRow) -> String, notSeen: (String) -> String,
            keep: (AdminLogEventRow) -> Boolean = { true },
        ): ChecklistStep {
            latest(names, keep)?.let { return ChecklistStep(step, title, StepStatus.SEEN, listOf(seen(it))) }
            return if (unknown(names)) ChecklistStep(step, title, StepStatus.UNKNOWN, listOf(UNKNOWN_LINE))
            else ChecklistStep(step, title, StepStatus.NOT_SEEN, listOf(notSeen(since(names))))
        }

        val steps = mutableListOf<ChecklistStep>()
        val suspendedOn = if (input.kind == LeaverKind.SUSPENDED) latest(setOf("SUSPEND_USER"))?.occurredAt?.atZone(zone)?.toLocalDate() else null
        if (input.kind == LeaverKind.SUSPENDED) {
            // Spec 2026-11-20 §4.3: Google's own disablement, when its sign-in log shows one, replaces the guess that it may have.
            val disabled = input.googleDisabled
                .filter { it.targetKind == AdminLogTargetKind.SEAT && it.targetSeatId == input.seatId && GoogleFlagged.disabledReason(it.name) != null }
                .maxByOrNull { it.occurredAt }
            val byGoogle = disabled?.let { ". Google disabled this account on ${day(it.occurredAt)} (${GoogleFlagged.disabledReason(it.name)})." }
                ?: ", or Google may have suspended it."
            steps += logStep(LeaverStep.SUSPENDED, "Suspended", setOf("SUSPEND_USER"), { "Suspended on ${day(it.occurredAt)} by ${labels.actor(it)}." },
                { w -> "Suspended. The admin log since $w does not say when: it may be older$byGoogle" })
        }
        // Ruling 268: a deletion before the day the seat was last seen (deleted and restored then) is not this departure's.
        fun thisDeparture(e: AdminLogEventRow) = input.goneAfter?.let { !e.occurredAt.atZone(zone).toLocalDate().isBefore(it) } ?: true
        val earlierDeletion = input.kind == LeaverKind.GONE && events.any { it.name == "DELETE_USER" && !thisDeparture(it) }
        val deletion = if (input.kind == LeaverKind.GONE) latest(setOf("DELETE_USER"), ::thisDeparture) else null
        if (input.kind == LeaverKind.GONE) {
            steps += logStep(LeaverStep.DELETED, "Deleted", setOf("DELETE_USER"), { "Deleted on ${day(it.occurredAt)} by ${labels.actor(it)}." }, { w ->
                // With an earlier deletion in the view, "since W shows no deletion" would be false: it is said from goneAfter.
                val from = input.goneAfter?.takeIf { earlierDeletion }?.format(SavingsLabels.longDate) ?: w
                input.goneAfter?.let { "Gone after ${it.format(SavingsLabels.longDate)}. The admin log since $from shows no deletion." }
                    ?: "Gone from the directory. The admin log since $from shows no deletion."
            }, keep = ::thisDeparture)
        }
        steps += logStep(LeaverStep.DATA_TRANSFER, "Data transfer", setOf("CREATE_DATA_TRANSFER_REQUEST"), { e ->
            // Ruling 224. Requested only: the log never shows that a transfer finished.
            val apps = (e.details["apps"] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
            val destination = labels.seat(e.details["destinationSeatId"] as? String)
                ?: (e.details["destinationDomain"] as? String)?.let { "an address at $it" } ?: "another account"
            "Transfer of ${if (apps.isEmpty()) "data" else apps.joinToString(", ")} to $destination requested on ${day(e.occurredAt)}. " +
                "The log does not show whether it finished: check Data transfers in the Admin console."
        }, { w -> "No transfer requested in the admin log since $w." })
        // The forwarding row names the account by its address then: credited only when this scan read the renames (ruling 256).
        val forwarding = input.forwarding?.takeIf { scan != null && !scan.wholeLogUnread && AdminLogEvents.RENAME_USER in scan.readEvents }
        steps += mail(events, forwarding, ::day, since(ROUTING), unknown(ROUTING))
        steps += logStep(LeaverStep.APP_ACCESS, "App access and sign-in", AdminLogEvents.ACCESS_REVOKED, { e ->
            if (e.name == "RESET_SIGNIN_COOKIES") "Signed out of every session on ${day(e.occurredAt)}." else "App access revoked on ${day(e.occurredAt)}."
        }, { w -> "No app access revoked in the admin log since $w." })
        if (input.kind == LeaverKind.SUSPENDED) steps += storage(input)
        if (deletion != null) steps += restore(deletion.occurredAt.atZone(zone).toLocalDate(), today)
        mailAccess(events, ::day, zone)?.let { steps += it }
        // Re-review R-2 (ruling 1039): a deleted account matches no seat, so its devices are not on Security: the line as before.
        val visibleLines = input.devices?.takeIf { input.kind == LeaverKind.SUSPENDED }
            ?.let { d -> listOfNotNull(devicesLine(d), NOT_VISIBLE_DEVICES_READ_LINE) } ?: listOf(NOT_VISIBLE_LINE)
        steps += ChecklistStep(
            LeaverStep.NOT_VISIBLE, "Not visible to Radar", StepStatus.INFO, visibleLines,
            // Spec §3.2: Groups, Devices and Data transfers are linked only once their console paths are checked live.
            listOf(ChecklistLink("Users", ProposalRules.CONSOLE_USERS)),
        )
        return LeaverEntry(input.seatId, input.kind, steps, logRead, suspendedOn)
    }

    /**
     * Ruling 222: a route is in place while no later removal names its domain; forwarding by the account itself is feature 14's
     * and makes the step Seen whatever the routing names' state. "None is in place" is a Not seen, so it needs a full read.
     */
    private fun mail(events: List<AdminLogEventRow>, forwarding: ForwardingFact?, day: (Instant) -> String, w: String, unknown: Boolean): ChecklistStep {
        val title = "Mail"
        val routing = events.filter { it.name in ROUTING }.sortedBy { it.occurredAt }
        val inPlace = routing.filter { it.name == "MAIL_ROUTING_DESTINATION_ADDED" }.groupBy { it.details["destinationDomain"] as? String }
            .mapNotNull { (domain, adds) ->
                val added = adds.maxBy { it.occurredAt }
                val removedLater = routing.any {
                    it.name == "MAIL_ROUTING_DESTINATION_REMOVED" && it.details["destinationDomain"] as? String == domain && it.occurredAt.isAfter(added.occurredAt)
                }
                if (removedLater) null else added.occurredAt to "Routed to an address at ${domain ?: "another domain"} since ${day(added.occurredAt)}."
            }
            .sortedBy { it.first }.map { it.second }
        val forwarded = forwarding?.let { "Forwarding to ${it.destinationDomain} turned on ${day(it.turnedOnAt)} by the account itself." }
        val seen = inPlace + listOfNotNull(forwarded)
        if (seen.isNotEmpty()) return ChecklistStep(LeaverStep.MAIL, title, StepStatus.SEEN, seen)
        if (unknown) return ChecklistStep(LeaverStep.MAIL, title, StepStatus.UNKNOWN, listOf(UNKNOWN_LINE))
        routing.lastOrNull { it.name == "MAIL_ROUTING_DESTINATION_REMOVED" }?.let { r ->
            return ChecklistStep(LeaverStep.MAIL, title, StepStatus.NOT_SEEN, listOf(
                "Mail routing to an address at ${r.details["destinationDomain"] ?: "another domain"} was removed on ${day(r.occurredAt)}; none is in place in the admin log since $w.",
            ))
        }
        return ChecklistStep(LeaverStep.MAIL, title, StepStatus.NOT_SEEN, listOf(
            "No mail routing for this account in the admin log since $w. A Gmail routing rule, a group or a delegate would not show here.",
        ))
    }

    /** Ruling 107's wording, as the release sentence says it: under 1 GB is "less than 1 GB", a known zero included. */
    private fun storage(input: LeaverInput): ChecklistStep {
        val mb = input.usedMb?.takeIf { it >= 0 }
        val date = input.storageReportDate
        if (mb == null || date == null) return ChecklistStep(LeaverStep.STORAGE, "Storage", StepStatus.UNKNOWN, listOf("Not known on this scan."))
        val size = if (mb < StorageCheck.MB_PER_GB) "less than 1 GB" else "about ${StorageCheck.wholeGb(mb)} GB"
        return ChecklistStep(LeaverStep.STORAGE, "Storage", StepStatus.INFO, listOf("Holds $size (Google's usage report of ${date.format(SavingsLabels.longDate)})."))
    }

    /**
     * Spec §3.2 "Dates": E = the deletion's tenant-zone date + 19, the last whole day always inside the 20 (ruling 114's
     * reasoning), the same last day the stored USER_GONE sentence names ([ProposalText.userDeleted]).
     */
    private fun restore(deletedOn: LocalDate, today: LocalDate): ChecklistStep {
        val e = deletedOn.plusDays(ProposalText.RESTORE_DAYS - 1)
        val n = ChronoUnit.DAYS.between(today, e)
        val by = "Restore by ${e.format(SavingsLabels.longDate)}"
        val last = when {
            n > 1 -> "$by: $n days left."
            n == 1L -> "$by: 1 day left."
            n == 0L -> "$by: today is the last whole day."
            else -> "The window may have closed on ${deletedOn.plusDays(ProposalText.RESTORE_DAYS).format(SavingsLabels.longDate)}."
        }
        return ChecklistStep(LeaverStep.RESTORE_WINDOW, "Restore window", StepStatus.INFO,
            listOf("Google lets you restore a deleted user for ${ProposalText.RESTORE_DAYS} days.", last))
    }

    /** Ruling 223: shown only when the log shows something; the latest export and the latest monitor. */
    private fun mailAccess(events: List<AdminLogEventRow>, day: (Instant) -> String, zone: ZoneId): ChecklistStep? {
        val dump = events.filter { it.name == "REQUEST_MAILBOX_DUMP" }.maxByOrNull { it.occurredAt }
        val monitor = events.filter { it.name == "CREATE_EMAIL_MONITOR" }.maxByOrNull { it.occurredAt }
        val removed = monitor?.let { m -> events.filter { it.name == "DELETE_EMAIL_MONITOR" && it.occurredAt.isAfter(m.occurredAt) }.minByOrNull { it.occurredAt } }
        val lines = listOfNotNull(
            dump?.let { "Mailbox export requested on ${day(it.occurredAt)}." },
            monitor?.let { m ->
                "Email monitor set up on ${day(m.occurredAt)}" + ((m.details["endsAt"] as? String)?.let { ", until ${AdminLogSentences.dateOf(it, zone)}" } ?: "") + "." +
                    (removed?.let { " It was removed on ${day(it.occurredAt)}." } ?: "")
            },
        )
        return if (lines.isEmpty()) null else ChecklistStep(LeaverStep.MAIL_ACCESS, "Mail access by admins", StepStatus.SEEN, lines)
    }
}

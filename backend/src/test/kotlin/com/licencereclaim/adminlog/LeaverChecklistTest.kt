package com.licencereclaim.adminlog

import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Spec §3.2's statuses and sentences, verbatim; ruling 221's summary; every unknown path. */
class LeaverChecklistTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val admin = UUID.randomUUID()
    private val seat = UUID.randomUUID()
    private val alice = UUID.randomUUID()
    private val labels = AdminLogLabels(mapOf(admin to "admin@x.test", seat to "leaver@x.test", alice to "alice@x.test"))
    private val end = Instant.parse("2026-11-19T08:00:00Z")
    private val all = AdminLogEvents.NAMES.toSet()
    private val scan = AdminLogScanRecord(true, null, end, all, emptySet(), emptySet(), 0)
    private val today = LocalDate.of(2026, 11, 19)

    private fun e(name: String, at: String, details: Map<String, Any?> = emptyMap(), actor: AdminLogActorKind = AdminLogActorKind.SEAT) =
        AdminLogEventRow("$name$at", name, AdminLogEvents.group(name)!!, Instant.parse(at), actor, admin.takeIf { actor == AdminLogActorKind.SEAT }, null,
            AdminLogTargetKind.SEAT, seat, details, UUID.randomUUID(), end)

    private fun input(kind: LeaverKind, vararg events: AdminLogEventRow, usedMb: Long? = null, forwarding: ForwardingFact? = null, goneAfter: LocalDate? = null) =
        LeaverInput(seat, kind, events.toList(), goneAfter, usedMb, usedMb?.let { LocalDate.of(2026, 11, 16) }, forwarding)

    private fun build(i: LeaverInput, sc: AdminLogScanRecord? = scan, on: LocalDate = today) = LeaverChecklist.build(i, sc, labels, zone, on)
    private fun LeaverEntry.step(s: LeaverStep) = steps.single { it.step == s }

    @Test
    fun `mobile devices ruling 1032 - with the device read made, devices leave the not-visible line and only a positive count is said`() {
        fun lines(d: LeaverDevices?) = build(input(LeaverKind.SUSPENDED, e("SUSPEND_USER", "2026-10-10T09:30:00Z")).copy(devices = d)).step(LeaverStep.NOT_VISIBLE).lines
        assertThat(lines(null)).containsExactly(LeaverChecklist.NOT_VISIBLE_LINE)
        assertThat(lines(LeaverDevices(0, atLeast = false))).describedAs("none is never said").containsExactly(LeaverChecklist.NOT_VISIBLE_DEVICES_READ_LINE)
        assertThat(lines(LeaverDevices(1, atLeast = false))).containsExactly(
            "Google lists 1 phone or tablet for this account that was not wiped.", LeaverChecklist.NOT_VISIBLE_DEVICES_READ_LINE,
        )
        assertThat(lines(LeaverDevices(2, atLeast = true)).first()).isEqualTo("Google lists at least 2 phones or tablets for this account that were not wiped.")
        assertThat(LeaverChecklist.NOT_VISIBLE_DEVICES_READ_LINE).doesNotContain("devices,")
        // Re-review R-2 (ruling 1039): a deleted account's devices match no seat, so they are not on Security: the line as before.
        val gone = build(input(LeaverKind.GONE, e("DELETE_USER", "2026-10-10T09:30:00Z")).copy(devices = LeaverDevices(0, atLeast = false)))
        assertThat(gone.step(LeaverStep.NOT_VISIBLE).lines).containsExactly(LeaverChecklist.NOT_VISIBLE_LINE)
    }

    @Test
    fun `a suspended leaver with every step in the log`() {
        val entry = build(input(LeaverKind.SUSPENDED,
            e("SUSPEND_USER", "2026-10-10T09:30:00Z"),
            e("CREATE_DATA_TRANSFER_REQUEST", "2026-10-11T09:30:00Z", mapOf("apps" to listOf("Drive and Docs"), "destinationSeatId" to alice.toString())),
            e("MAIL_ROUTING_DESTINATION_ADDED", "2026-10-11T09:31:00Z", mapOf("destinationDomain" to "x.test")),
            e("REVOKE_3LO_TOKEN", "2026-10-12T09:30:00Z"),
            usedMb = 12_288,
        ))
        assertThat(entry.step(LeaverStep.SUSPENDED).lines).containsExactly("Suspended on 10 October 2026 by admin@x.test.")
        assertThat(entry.step(LeaverStep.DATA_TRANSFER).lines).containsExactly(
            "Transfer of Drive and Docs to alice@x.test requested on 11 October 2026. The log does not show whether it finished: check Data transfers in the Admin console.",
        )
        assertThat(entry.step(LeaverStep.MAIL).lines).containsExactly("Routed to an address at x.test since 11 October 2026.")
        assertThat(entry.step(LeaverStep.APP_ACCESS).lines).containsExactly("App access revoked on 12 October 2026.")
        assertThat(entry.step(LeaverStep.STORAGE).lines).containsExactly("Holds about 12 GB (Google's usage report of 16 November 2026).")
        assertThat(entry.step(LeaverStep.NOT_VISIBLE).lines).containsExactly(
            "Groups, devices, Gmail delegates and files shared with others are not in what Radar reads. Check them in the Admin console:",
        )
        assertThat(entry.step(LeaverStep.NOT_VISIBLE).links.map { it.url }).containsExactly("https://admin.google.com/ac/users")
        assertThat(entry.summary).isEqualTo(LeaverSummary(4, 4, 0, true))
        assertThat(entry.steps.map { it.step }).doesNotContain(LeaverStep.DELETED, LeaverStep.RESTORE_WINDOW, LeaverStep.MAIL_ACCESS)
    }

    @Test
    fun `a suspended leaver with nothing else in the log says what the log cannot see`() {
        val entry = build(input(LeaverKind.SUSPENDED, e("SUSPEND_USER", "2026-10-01T09:30:00Z"), e("REQUEST_MAILBOX_DUMP", "2026-10-05T09:30:00Z"), usedMb = 300))
        assertThat(entry.step(LeaverStep.DATA_TRANSFER).lines).containsExactly("No transfer requested in the admin log since 23 May 2026.")
        assertThat(entry.step(LeaverStep.MAIL).lines).containsExactly(
            "No mail routing for this account in the admin log since 23 May 2026. A Gmail routing rule, a group or a delegate would not show here.",
        )
        assertThat(entry.step(LeaverStep.APP_ACCESS).lines).containsExactly("No app access revoked in the admin log since 23 May 2026.")
        assertThat(entry.step(LeaverStep.STORAGE).lines).containsExactly("Holds less than 1 GB (Google's usage report of 16 November 2026).")
        assertThat(entry.step(LeaverStep.MAIL_ACCESS).lines).containsExactly("Mailbox export requested on 5 October 2026.")
        assertThat(entry.summary).isEqualTo(LeaverSummary(1, 4, 0, true))
        val unsaid = build(input(LeaverKind.SUSPENDED))
        assertThat(unsaid.step(LeaverStep.SUSPENDED).lines).containsExactly(
            "Suspended. The admin log since 23 May 2026 does not say when: it may be older, or Google may have suspended it.",
        )
        assertThat(unsaid.step(LeaverStep.STORAGE).lines).containsExactly("Not known on this scan.")
    }

    @Test
    fun `a scan viewed days later says Not seen only from where the kept events still reach`() {
        // Pruning drops events older than today minus the window: ten days on, the 180 days read from 23 May begin on 2 June.
        val later = build(input(LeaverKind.SUSPENDED), on = LocalDate.of(2026, 11, 29))
        assertThat(later.step(LeaverStep.DATA_TRANSFER).lines).containsExactly("No transfer requested in the admin log since 2 June 2026.")
        assertThat(later.step(LeaverStep.SUSPENDED).lines).containsExactly(
            "Suspended. The admin log since 2 June 2026 does not say when: it may be older, or Google may have suspended it.",
        )
        assertThat(later.step(LeaverStep.MAIL).lines.single()).startsWith("No mail routing for this account in the admin log since 2 June 2026.")
        assertThat(later.step(LeaverStep.APP_ACCESS).lines).containsExactly("No app access revoked in the admin log since 2 June 2026.")
        // On the scan's own day the read's start is still the later of the two.
        assertThat(build(input(LeaverKind.SUSPENDED)).step(LeaverStep.DATA_TRANSFER).lines).containsExactly("No transfer requested in the admin log since 23 May 2026.")
    }

    @Test
    fun `with RENAME_USER unread no step is ever Not seen`() {
        val entry = build(input(LeaverKind.SUSPENDED, e("SUSPEND_USER", "2026-10-01T09:30:00Z")), sc = scan.copy(readEvents = all - "RENAME_USER", unreadEvents = setOf("RENAME_USER")))
        assertThat(entry.steps.filter { it.step in LeaverChecklist.LOG_STEPS }.map { it.status }).doesNotContain(StepStatus.NOT_SEEN)
        assertThat(entry.step(LeaverStep.SUSPENDED).status).describedAs("what was seen stays seen").isEqualTo(StepStatus.SEEN)
        assertThat(entry.step(LeaverStep.DATA_TRANSFER).lines).containsExactly("Could not check on this scan.")
        assertThat(entry.summary).isEqualTo(LeaverSummary(1, 4, 3, true))
    }

    @Test
    fun `an unread step, an unread log and unmatched targets with no event for the seat are unknown`() {
        val noTransfer = build(input(LeaverKind.SUSPENDED), sc = scan.copy(readEvents = all - "CREATE_DATA_TRANSFER_REQUEST", notReadableEvents = setOf("CREATE_DATA_TRANSFER_REQUEST")))
        assertThat(noTransfer.step(LeaverStep.DATA_TRANSFER).status).isEqualTo(StepStatus.UNKNOWN)
        assertThat(noTransfer.step(LeaverStep.MAIL).status).isEqualTo(StepStatus.NOT_SEEN)
        assertThat(build(input(LeaverKind.SUSPENDED), sc = null).summary).isEqualTo(LeaverSummary(0, 4, 4, false))
        assertThat(build(input(LeaverKind.SUSPENDED), sc = scan.copy(fetched = false)).summary.logRead).isFalse()
        val unmatched = build(input(LeaverKind.SUSPENDED), sc = scan.copy(unmatchedTargets = 1))
        assertThat(unmatched.steps.filter { it.step in LeaverChecklist.LOG_STEPS }.map { it.status }).containsOnly(StepStatus.UNKNOWN)
    }

    @Test
    fun `a deletion at 23 30 in Berlin is dated by Berlin's day and counts down to the last whole day`() {
        // 22:30 UTC on 1 November is 23:30 in Berlin: still 1 November there. E = 1 + 19 = 20 November.
        val deleted = e("DELETE_USER", "2026-11-01T22:30:00Z")
        fun restore(on: LocalDate) = build(input(LeaverKind.GONE, deleted, goneAfter = LocalDate.of(2026, 10, 28)), on = on).step(LeaverStep.RESTORE_WINDOW).lines
        assertThat(build(input(LeaverKind.GONE, deleted), on = today).step(LeaverStep.DELETED).lines).containsExactly("Deleted on 1 November 2026 by admin@x.test.")
        assertThat(restore(LocalDate.of(2026, 11, 18))).containsExactly("Google lets you restore a deleted user for 20 days.", "Restore by 20 November 2026: 2 days left.")
        assertThat(restore(LocalDate.of(2026, 11, 19))).containsExactly("Google lets you restore a deleted user for 20 days.", "Restore by 20 November 2026: 1 day left.")
        assertThat(restore(LocalDate.of(2026, 11, 20))).containsExactly("Google lets you restore a deleted user for 20 days.", "Restore by 20 November 2026: today is the last whole day.")
        assertThat(restore(LocalDate.of(2026, 11, 21))).containsExactly("Google lets you restore a deleted user for 20 days.", "The window may have closed on 21 November 2026.")
    }

    @Test
    fun `a gone account the log shows no deletion for says so, with no restore window`() {
        val entry = build(input(LeaverKind.GONE, goneAfter = LocalDate.of(2026, 11, 12)))
        assertThat(entry.step(LeaverStep.DELETED).lines).containsExactly("Gone after 12 November 2026. The admin log since 23 May 2026 shows no deletion.")
        assertThat(entry.steps.map { it.step }).doesNotContain(LeaverStep.RESTORE_WINDOW, LeaverStep.STORAGE, LeaverStep.SUSPENDED)
    }

    @Test
    fun `a deletion and restore from before the seat was last seen is not this departure, and gives no restore window`() {
        // Deleted on 1 September and restored, seen on the scan of 12 November, gone again: the newest deletion is not in the log.
        val entry = build(input(LeaverKind.GONE, e("DELETE_USER", "2026-09-01T09:30:00Z"), goneAfter = LocalDate.of(2026, 11, 12)))
        assertThat(entry.step(LeaverStep.DELETED).status).isEqualTo(StepStatus.NOT_SEEN)
        assertThat(entry.step(LeaverStep.DELETED).lines).containsExactly("Gone after 12 November 2026. The admin log since 12 November 2026 shows no deletion.")
        assertThat(entry.steps.map { it.step }).describedAs("never \"the window may have closed\" from the old deletion").doesNotContain(LeaverStep.RESTORE_WINDOW)
        // Its newest deletion in the log as well: that one is the departure, the older one changes nothing.
        val both = build(input(LeaverKind.GONE, e("DELETE_USER", "2026-09-01T09:30:00Z"), e("DELETE_USER", "2026-11-14T09:30:00Z"), goneAfter = LocalDate.of(2026, 11, 12)))
        assertThat(both.step(LeaverStep.DELETED).lines).containsExactly("Deleted on 14 November 2026 by admin@x.test.")
        assertThat(both.step(LeaverStep.RESTORE_WINDOW).lines).contains("Restore by 3 December 2026: 14 days left.")
    }

    @Test
    fun `mail - a route removed is not in place, forwarding by the account itself is seen, and an email monitor shows with its end`() {
        val removed = build(input(LeaverKind.SUSPENDED,
            e("MAIL_ROUTING_DESTINATION_ADDED", "2026-10-01T09:30:00Z", mapOf("destinationDomain" to "x.test")),
            e("MAIL_ROUTING_DESTINATION_REMOVED", "2026-10-03T09:30:00Z", mapOf("destinationDomain" to "x.test")),
        ))
        assertThat(removed.step(LeaverStep.MAIL).status).isEqualTo(StepStatus.NOT_SEEN)
        assertThat(removed.step(LeaverStep.MAIL).lines).containsExactly(
            "Mail routing to an address at x.test was removed on 3 October 2026; none is in place in the admin log since 23 May 2026.",
        )
        val forwarded = build(input(LeaverKind.SUSPENDED, forwarding = ForwardingFact("agency-outside.example", Instant.parse("2026-11-07T09:30:00Z"))))
        assertThat(forwarded.step(LeaverStep.MAIL).status).isEqualTo(StepStatus.SEEN)
        assertThat(forwarded.step(LeaverStep.MAIL).lines).containsExactly("Forwarding to agency-outside.example turned on 7 November 2026 by the account itself.")
        val monitored = build(input(LeaverKind.SUSPENDED,
            e("CREATE_EMAIL_MONITOR", "2026-10-01T09:30:00Z", mapOf("destinationDomain" to "audit.example", "endsAt" to "2026-12-31T00:00:00Z")),
            e("DELETE_EMAIL_MONITOR", "2026-10-02T09:30:00Z"),
            e("RESET_SIGNIN_COOKIES", "2026-10-04T09:30:00Z"),
        ))
        assertThat(monitored.step(LeaverStep.MAIL_ACCESS).lines).containsExactly("Email monitor set up on 1 October 2026, until 31 December 2026. It was removed on 2 October 2026.")
        assertThat(monitored.step(LeaverStep.APP_ACCESS).lines).containsExactly("Signed out of every session on 4 October 2026.")
    }

    @Test
    fun `a removed route on a scan that could not read RENAME_USER is unknown, never Not seen`() {
        val entry = build(input(LeaverKind.SUSPENDED,
            e("MAIL_ROUTING_DESTINATION_ADDED", "2026-10-01T09:30:00Z", mapOf("destinationDomain" to "x.test")),
            e("MAIL_ROUTING_DESTINATION_REMOVED", "2026-10-03T09:30:00Z", mapOf("destinationDomain" to "x.test")),
        ), sc = scan.copy(readEvents = all - "RENAME_USER", unreadEvents = setOf("RENAME_USER")))
        assertThat(entry.step(LeaverStep.MAIL).status).isEqualTo(StepStatus.UNKNOWN)
        assertThat(entry.step(LeaverStep.MAIL).lines).containsExactly(LeaverChecklist.UNKNOWN_LINE)
        val addedUnread = build(input(LeaverKind.SUSPENDED,
            e("MAIL_ROUTING_DESTINATION_REMOVED", "2026-10-03T09:30:00Z", mapOf("destinationDomain" to "x.test")),
        ), sc = scan.copy(readEvents = all - "MAIL_ROUTING_DESTINATION_ADDED", notReadableEvents = setOf("MAIL_ROUTING_DESTINATION_ADDED")))
        assertThat(addedUnread.step(LeaverStep.MAIL).status).isEqualTo(StepStatus.UNKNOWN)
    }

    @Test
    fun `forwarding matched by address is credited only on a scan that read RENAME_USER`() {
        val fwd = ForwardingFact("agency-outside.example", Instant.parse("2026-11-07T09:30:00Z"))
        val noRenames = build(input(LeaverKind.SUSPENDED, forwarding = fwd), sc = scan.copy(readEvents = all - "RENAME_USER", unreadEvents = setOf("RENAME_USER")))
        assertThat(noRenames.step(LeaverStep.MAIL).status).isEqualTo(StepStatus.UNKNOWN)
        assertThat(noRenames.step(LeaverStep.MAIL).lines).containsExactly(LeaverChecklist.UNKNOWN_LINE)
        assertThat(build(input(LeaverKind.SUSPENDED, forwarding = fwd), sc = null).step(LeaverStep.MAIL).status).isEqualTo(StepStatus.UNKNOWN)
        assertThat(build(input(LeaverKind.SUSPENDED, forwarding = fwd), sc = scan.copy(fetched = false)).step(LeaverStep.MAIL).status).isEqualTo(StepStatus.UNKNOWN)
        val routedToo = build(input(LeaverKind.SUSPENDED,
            e("MAIL_ROUTING_DESTINATION_ADDED", "2026-10-01T09:30:00Z", mapOf("destinationDomain" to "x.test")), forwarding = fwd,
        ), sc = scan.copy(readEvents = all - "RENAME_USER"))
        assertThat(routedToo.step(LeaverStep.MAIL).lines).describedAs("the routing event was matched to the seat; the address-matched forwarding is not")
            .containsExactly("Routed to an address at x.test since 1 October 2026.")
    }

    @Test
    fun `a step Google or an automated process did is seen`() {
        val entry = build(input(LeaverKind.SUSPENDED, e("SUSPEND_USER", "2026-10-10T09:30:00Z", actor = AdminLogActorKind.SYSTEM)))
        assertThat(entry.step(LeaverStep.SUSPENDED).status).isEqualTo(StepStatus.SEEN)
        assertThat(entry.step(LeaverStep.SUSPENDED).lines).containsExactly("Suspended on 10 October 2026 by Google or an automated process.")
        assertThat(entry.summary.seen).isEqualTo(1)
    }

    @Test
    fun `an event not matched to this seat never makes a step seen`() {
        val unmatched = e("SUSPEND_USER", "2026-10-10T09:30:00Z").copy(targetKind = AdminLogTargetKind.UNMATCHED, targetSeatId = null)
        val seatGone = e("REVOKE_3LO_TOKEN", "2026-10-11T09:30:00Z").copy(targetSeatId = null)
        val otherSeat = e("CREATE_DATA_TRANSFER_REQUEST", "2026-10-12T09:30:00Z").copy(targetSeatId = alice)
        val entry = build(input(LeaverKind.SUSPENDED, unmatched, seatGone, otherSeat), sc = scan.copy(unmatchedTargets = 1))
        assertThat(entry.steps.filter { it.step in LeaverChecklist.LOG_STEPS }.map { it.status }).containsOnly(StepStatus.UNKNOWN)
        val read = build(input(LeaverKind.SUSPENDED, unmatched, seatGone, otherSeat))
        assertThat(read.step(LeaverStep.SUSPENDED).status).isEqualTo(StepStatus.NOT_SEEN)
        assertThat(read.step(LeaverStep.APP_ACCESS).status).isEqualTo(StepStatus.NOT_SEEN)
        assertThat(read.step(LeaverStep.DATA_TRANSFER).status).isEqualTo(StepStatus.NOT_SEEN)
    }

    @Test
    fun `a gone seat with its deletion seen on a scan that missed RENAME_USER keeps the deletion and the restore window`() {
        val entry = build(input(LeaverKind.GONE, e("DELETE_USER", "2026-11-10T09:30:00Z")), sc = scan.copy(readEvents = all - "RENAME_USER"))
        assertThat(entry.step(LeaverStep.DELETED).status).isEqualTo(StepStatus.SEEN)
        assertThat(entry.step(LeaverStep.RESTORE_WINDOW).lines).containsExactly("Google lets you restore a deleted user for 20 days.", "Restore by 29 November 2026: 10 days left.")
        assertThat(entry.summary).isEqualTo(LeaverSummary(1, 4, 3, true))
    }
}

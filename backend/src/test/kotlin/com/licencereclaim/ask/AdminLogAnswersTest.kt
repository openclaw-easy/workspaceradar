package com.licencereclaim.ask

import com.licencereclaim.adminlog.AdminLogLabels
import com.licencereclaim.adminlog.AdminLogSentences
import com.licencereclaim.agent.BriefingAdminLog
import com.licencereclaim.ask.AskFixtures.BERLIN
import com.licencereclaim.ask.AskFixtures.JOB
import com.licencereclaim.ask.AskFixtures.honest
import com.licencereclaim.ask.AskFixtures.scan
import com.licencereclaim.ask.AskFixtures.seat
import com.licencereclaim.google.AdminLogEvents
import com.licencereclaim.persistence.AdminLogActorKind
import com.licencereclaim.persistence.AdminLogEventRow
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.AdminLogTargetKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

class AdminLogAnswersTest {
    private val windowEnd = Instant.parse("2026-11-19T09:00:00Z")
    private val allRead = AdminLogScanRecord(true, null, windowEnd, AdminLogEvents.NAMES.toSet(), emptySet(), emptySet(), 0)
    private val emails = mapOf(seat(1) to "admin@example.test", seat(2) to "bob@example.test", seat(3) to "small@example.test", seat(4) to "leaver@example.test")

    private fun event(name: String, at: String, target: Int, actor: AdminLogActorKind = AdminLogActorKind.SEAT) = AdminLogEventRow(
        key = "$at|$name|$target", name = name, group = AdminLogEvents.group(name)!!, occurredAt = Instant.parse(at), actorKind = actor,
        actorSeatId = seat(1).takeIf { actor == AdminLogActorKind.SEAT }, actorDomain = null, targetKind = AdminLogTargetKind.SEAT,
        targetSeatId = seat(target), details = emptyMap(), firstScanJobId = JOB, firstSeenAt = windowEnd,
    )

    // ---- shared ----

    @Test
    fun `no admin-log read, or the whole log unread, is unknown and never none`() {
        val notRead = honest(AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(null, BriefingAdminLog.NONE, emptyList(), emails)))
        assertThat(notRead.state).isEqualTo(AskState.UNKNOWN)
        assertThat(notRead.sentence).isEqualTo("This scan did not read Google's admin log.")
        val unread = allRead.copy(fetched = false, readEvents = emptySet())
        val a = honest(AdminLogAnswers.mailAccess(scan(), MailAccessInputs(unread, emptyList(), emails)))
        assertThat(a.state).isEqualTo(AskState.UNKNOWN)
        assertThat(a.sentence).isEqualTo("Google's admin log could not be read on this scan, so Radar cannot say what changed. That does not mean nothing did.")
    }

    // ---- ADMIN_CHANGES ----

    @Test
    fun `admin changes take Home's admin-log sentence, and list the newest changes a person made`() {
        val b = BriefingAdminLog(emailMonitors = 1, twoSvOff = 1, appSettings = 4, apps = 1, firstLook = true)
        val events = listOf(
            event("CREATE_EMAIL_MONITOR", "2026-11-16T09:30:00Z", 2),
            event("TURN_OFF_2_STEP_VERIFICATION", "2026-11-17T09:30:00Z", 3),
            event("UNSUSPEND_USER", "2026-11-18T09:30:00Z", 4, actor = AdminLogActorKind.SYSTEM),
        )
        val a = AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, b, events, emails))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo(
            "In Google's admin log in the 7 days before this scan: 1 email monitor set up, 2-step verification turned off for 1 account, 4 app settings changed in 1 app.",
        )
        val labels = AdminLogLabels(emails)
        assertThat(a.items.map { it.label to it.detail }).describedAs("newest first, automated ones left out").containsExactly(
            "17 November 2026, 10:30" to AdminLogSentences.sentence(events[1], labels, BERLIN),
            "16 November 2026, 10:30" to AdminLogSentences.sentence(events[0], labels, BERLIN),
        )
        assertThat(a.next.single().href).isEqualTo("/security#admin-changes")
        assertThat(a.listHref).describedAs("every listed change is in Security's default 30-day view").isEqualTo("/security#admin-changes")
    }

    @Test
    fun `admin changes link the 6-month view only when a listed change is older than Security's default 30 days (ruling 366)`() {
        val b = BriefingAdminLog(suspended = 1, since = LocalDate.of(2026, 10, 10))
        // windowEnd less 30 days is 20 October 2026 09:00 UTC; the default view keeps only what is strictly later.
        val inside = AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, b, listOf(event("SUSPEND_USER", "2026-10-20T09:00:01Z", 4)), emails))
        assertThat(inside.listHref).isEqualTo("/security#admin-changes")
        assertThat(inside.next.single().href).isEqualTo("/security#admin-changes")
        val edge = AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, b, listOf(event("SUSPEND_USER", "2026-10-20T09:00:00Z", 4)), emails))
        assertThat(edge.listHref).isEqualTo("/security?adminLog=full#admin-changes")
        assertThat(edge.next.single().href).isEqualTo("/security?adminLog=full#admin-changes")
        // An automated event is not listed, so it never widens the link.
        val system = AdminLogAnswers.adminChanges(
            scan(), AdminChangesInputs(allRead, b, listOf(event("UNSUSPEND_USER", "2026-10-12T09:00:00Z", 4, actor = AdminLogActorKind.SYSTEM)), emails),
        )
        assertThat(system.listHref).isEqualTo("/security#admin-changes")
    }

    @Test
    fun `nothing new is said for the kinds Radar reads, and only for the part it could read`() {
        val clear = AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, BriefingAdminLog(since = LocalDate.of(2026, 11, 12)), emptyList(), emails))
        assertThat(clear.sentence).isEqualTo("No admin changes of the kinds Radar reads since 12 November 2026.")
        val first = AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, BriefingAdminLog(firstLook = true), emptyList(), emails))
        assertThat(first.sentence).isEqualTo("No admin changes of the kinds Radar reads in the 7 days before this scan.")
        val part = honest(AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, BriefingAdminLog(since = LocalDate.of(2026, 11, 12), incomplete = true), emptyList(), emails)))
        assertThat(part.state).isEqualTo(AskState.PARTIAL)
        assertThat(part.sentence).isEqualTo("Radar found no admin changes since 12 November 2026 in the part of the log it could read.")
        val partWithNews = AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, BriefingAdminLog(suspended = 1, since = LocalDate.of(2026, 11, 12), incomplete = true), emptyList(), emails))
        assertThat(partWithNews.state).isEqualTo(AskState.PARTIAL)
        assertThat(partWithNews.sentence).describedAs("said once, by the lead (ruling 290)").endsWith("1 account suspended. Part of the log could not be read on this scan.")
        assertThat(partWithNews.notes).isEmpty()
    }

    @Test
    fun `a since-dated lead with the new rows a person made listed, and the month in full`() {
        val b = BriefingAdminLog(suspended = 1, since = LocalDate.of(2026, 9, 2))
        val events = listOf(
            event("SUSPEND_USER", "2026-09-08T09:30:00Z", 4),
            event("RENAME_USER", "2026-09-10T09:30:00Z", 3),
            event("UNSUSPEND_USER", "2026-09-11T09:30:00Z", 2, actor = AdminLogActorKind.SYSTEM),
        )
        val a = AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, b, events, emails))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("In Google's admin log since 2 September 2026: 1 account suspended.")
        assertThat(a.items.map { it.label }).describedAs("never \"Sept\"").containsExactly("10 September 2026, 11:30", "8 September 2026, 11:30")
        assertThat(a.moreCount).isZero()
    }

    @Test
    fun `changes the briefing does not count are never answered as none`() {
        // An unsuspension a person made is new on the scan but is none of the lead's bits: the answer must not say "No admin changes".
        val events = listOf(event("UNSUSPEND_USER", "2026-11-18T09:30:00Z", 4))
        val b = BriefingAdminLog(since = LocalDate.of(2026, 11, 12))
        val a = AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, b, events, emails))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("Google's admin log shows changes a person made since 12 November 2026, none of them of the kinds the weekly briefing counts.")
        assertThat(a.items).hasSize(1)
        val part = honest(AdminLogAnswers.adminChanges(scan(), AdminChangesInputs(allRead, b.copy(incomplete = true), events, emails)))
        assertThat(part.state).isEqualTo(AskState.PARTIAL)
        assertThat(part.sentence).endsWith(" Part of the log could not be read on this scan.")
    }

    // ---- MAIL_ACCESS ----

    @Test
    fun `mailbox exports, email monitors and mail routing since the read began, newest first`() {
        val view = listOf(
            event("CREATE_EMAIL_MONITOR", "2026-11-16T09:30:00Z", 2),
            event("REQUEST_MAILBOX_DUMP", "2026-10-05T09:30:00Z", 3),
            event("MAIL_ROUTING_DESTINATION_ADDED", "2026-10-11T09:30:00Z", 4),
            event("SUSPEND_USER", "2026-10-10T09:30:00Z", 4),
        )
        val a = AdminLogAnswers.mailAccess(scan(), MailAccessInputs(allRead, view, emails))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo(
            "Google's admin log since 24 May 2026 shows 1 mailbox export requested, 1 email monitor set up, mail of 1 account routed to another address.",
        )
        assertThat(a.notes).containsExactly("Gmail delegation and a person's own forwarding are not in the admin log.")
        assertThat(a.items.map { it.label }).containsExactly("16 November 2026, 10:30", "11 October 2026, 11:30", "5 October 2026, 11:30")
        assertThat(a.figures.single().value).describedAs("one per listed event").isEqualTo(a.items.size.toLong() + a.moreCount)
        assertThat(a.figures.single().source).isEqualTo("Security, Admin changes, scan of 19 November 2026")
        // Ruling 366: the count is of the 180-day view, so the list it links opens Security in its 6-month view, where the
        // October export and routing are; the default 30 days would not show them.
        assertThat(a.listHref).isEqualTo("/security?adminLog=full#admin-changes")
        assertThat(a.next.single().href).isEqualTo("/security?adminLog=full#admin-changes")
    }

    @Test
    fun `a monitor removed is listed and counted as an event, not as one set up`() {
        val view = listOf(event("CREATE_EMAIL_MONITOR", "2026-11-10T09:30:00Z", 2), event("DELETE_EMAIL_MONITOR", "2026-11-16T09:30:00Z", 2))
        val a = AdminLogAnswers.mailAccess(scan(), MailAccessInputs(allRead, view, emails))
        assertThat(a.sentence).isEqualTo("Google's admin log since 24 May 2026 shows 1 email monitor set up.")
        assertThat(a.items).hasSize(2)
        assertThat(a.figures.single().value).isEqualTo(2)
    }

    @Test
    fun `no mail access is a true none only when every name and the renames were read`() {
        val none = AdminLogAnswers.mailAccess(scan(), MailAccessInputs(allRead, emptyList(), emails))
        assertThat(none.sentence).isEqualTo("No mailbox export, email monitor or mail routing is in Google's admin log since 24 May 2026.")
        val noRenames = allRead.copy(readEvents = allRead.readEvents - AdminLogEvents.RENAME_USER)
        val part = honest(AdminLogAnswers.mailAccess(scan(), MailAccessInputs(noRenames, emptyList(), emails)))
        assertThat(part.state).isEqualTo(AskState.PARTIAL)
        assertThat(part.sentence).isEqualTo("Radar found none since 24 May 2026 in the part of the log it could read.")
        assertThat(part.notes).containsExactly(
            "Part of the log could not be read on this scan, so some of these may be missing.",
            "Gmail delegation and a person's own forwarding are not in the admin log.",
        )
    }

    @Test
    fun `the read's since never reaches back past what pruning keeps (ruling 269)`() {
        // Read 180 days back from 19 November 2026 09:00 UTC (23 May in Berlin); asked on 20 November, pruning keeps from 24 May.
        assertThat(allRead.readSince(AdminLogAnswers.MAIL_ACCESS_EVENTS, BERLIN, LocalDate.of(2026, 11, 20))).isEqualTo(LocalDate.of(2026, 5, 24))
        assertThat(allRead.readSince(AdminLogAnswers.MAIL_ACCESS_EVENTS, BERLIN, LocalDate.of(2026, 11, 19))).isEqualTo(LocalDate.of(2026, 5, 23))
        assertThat(allRead.readSince(setOf("NOT_AN_EVENT"), BERLIN, LocalDate.of(2026, 11, 19))).isNull()
    }
}

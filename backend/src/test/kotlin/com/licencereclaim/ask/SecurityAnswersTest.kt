package com.licencereclaim.ask

import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalRules
import com.licencereclaim.ask.AskFixtures.finding
import com.licencereclaim.ask.AskFixtures.honest
import com.licencereclaim.ask.AskFixtures.proposal
import com.licencereclaim.ask.AskFixtures.scan
import com.licencereclaim.ask.AskFixtures.seat
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.hygiene.SeatHygiene
import com.licencereclaim.persistence.ForwardingRow
import com.licencereclaim.persistence.ForwardingScanRecord
import com.licencereclaim.persistence.HygieneScanRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class SecurityAnswersTest {
    private val report = HygieneScanRecord(true, null, LocalDate.of(2026, 11, 16))
    private val emails = mapOf(seat(1) to "admin@example.test", seat(2) to "carol@example.test", seat(3) to "erin@example.test", seat(4) to "bob@example.test", seat(5) to "gone@example.test")
    private fun h(n: Int, twoSv: Boolean?, admin: Boolean? = false, superAdmin: Boolean? = false, enforced: Boolean? = false, suspended: Boolean = false, signIn: Instant? = null) =
        SeatHygiene(seat(n), true, twoSv, enforced, null, null, null, null, null, null, null, suspended = suspended, admin = admin, superAdmin = superAdmin, lastSignInAt = signIn)
    private val none = OpenProposals(emptyList(), emptyList())
    private val alarm = Regex("\\b(critical|danger|risk|at risk|urgent|breach|vulnerable)\\b")
    private fun calm(a: AskAnswer): AskAnswer {
        val words = (listOf(a.sentence) + a.notes + a.items.flatMap { listOf(it.label, it.detail) }).joinToString(" ").lowercase()
        assertThat(alarm.containsMatchIn(words)).describedAs("alarm word in: $words").isFalse()
        return honest(a)
    }

    // ---- shared ----

    @Test
    fun `an unread account report is unknown for both hygiene questions`() {
        for (record in listOf(null, HygieneScanRecord(false, "NO_REPORT_DATA", null))) {
            val inputs = HygieneInputs(record, emptyList(), emails, emptyList(), none)
            val no2sv = calm(SecurityAnswers.adminsNo2sv(scan(), inputs))
            assertThat(no2sv.state).isEqualTo(AskState.UNKNOWN)
            assertThat(no2sv.sentence).isEqualTo("Radar could not read Google's account report on this scan, so it cannot say who uses 2-step verification.")
            val who = calm(SecurityAnswers.whoAdmins(scan(), inputs))
            assertThat(who.sentence).isEqualTo("Radar could not read Google's account report on this scan, so it cannot say who holds an admin role.")
        }
    }

    @Test
    fun `the hygiene population is summarise's own`() {
        val rows = listOf(h(1, true), h(2, false, suspended = true), h(3, false).copy(archived = true))
        assertThat(HygieneEngine.active(rows).map { it.seatId }).containsExactly(seat(1))
        assertThat(HygieneEngine().summarise(rows).seatCount).isEqualTo(HygieneEngine.active(rows).size)
    }

    // ---- ADMINS_NO_2SV ----

    @Test
    fun `every admin with 2-step verification, and the domain-wide count`() {
        val rows = listOf(h(1, true, admin = true, superAdmin = true), h(2, true), h(3, false), h(4, true), h(5, false, suspended = true))
        val no2sv = finding(FindingKind.NO_2SV, seat(3), details = mapOf("enforced" to false))
        val review = proposal(ProposalKind.REVIEW, null, listOf(no2sv), minor = null, about = FindingKind.NO_2SV)
        val a = calm(SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(report, rows, emails, listOf(no2sv), OpenProposals(listOf(review), listOf(no2sv)))))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("Every admin account uses 2-step verification: 1 of 1 (Google's account report of 16 November 2026).")
        assertThat(a.notes).containsExactly("Across all 4 active accounts, 1 has none.", "Google reports it is not enforced for 1 of them.")
        assertThat(a.next.map { it.label }).containsExactly("Review", "See account hygiene", "Open 2-step verification in the Admin console")
        assertThat(a.next.first().proposalIds).containsExactly(review.id)
        assertThat(a.next.last().href).isEqualTo(ProposalRules.CONSOLE_2SV)
        val summary = HygieneEngine().summarise(rows)
        assertThat(a.figures.map { it.value }).describedAs("Security's own tallies").containsExactly(
            summary.adminsTwoSvEnrolled.no.toLong(), summary.twoSvEnrolled.no.toLong(),
        )
        assertThat(a.figures.map { it.source }).containsExactly(
            "Security, Admins with 2-step verification: the admins reported without it, scan of 19 November 2026",
            "Security, Enrolled in 2-step verification: the active accounts reported without it, scan of 19 November 2026",
        )
    }

    @Test
    fun `admins without 2-step verification, super admins first`() {
        val rows = listOf(h(2, false, admin = true), h(1, false, admin = true, superAdmin = true), h(4, true, admin = true))
        val a = calm(SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(report, rows, emails, emptyList(), none)))
        assertThat(a.sentence).isEqualTo("2 of 3 admin accounts have no 2-step verification (Google's account report of 16 November 2026).")
        assertThat(a.items.map { it.label to it.detail }).containsExactly("admin@example.test" to "super admin", "carol@example.test" to "admin role")
        assertThat(a.notes).contains("Across all 3 active accounts, 2 have none.")
    }

    @Test
    fun `what Google did not say makes the answer partial, never every`() {
        val rows = listOf(h(1, true, admin = true, superAdmin = true), h(2, null, admin = true), h(3, true, admin = null))
        val a = calm(SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(report, rows, emails, emptyList(), none)))
        assertThat(a.state).isEqualTo(AskState.PARTIAL)
        assertThat(a.sentence).isEqualTo("Of the 1 admin account Google reported on, all use 2-step verification (Google's account report of 16 November 2026).")
        assertThat(a.notes).contains("For 1 admin account, Google's report did not say.", "Google did not say whether 1 account holds an admin role.")
        assertThat(a.notes).contains("Across all 3 active accounts, 0 have none. Google did not say for 1 of them.")
    }

    @Test
    fun `with everyone on 2-step verification the domain-wide sentence says each uses it`() {
        val a = SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(report, listOf(h(1, true, admin = true, superAdmin = true), h(2, true)), emails, emptyList(), none))
        assertThat(a.notes).contains("Across all 2 active accounts, each uses 2-step verification.")
    }

    @Test
    fun `a report naming no admin says what it shows, never every`() {
        for ((role, state) in listOf(false to AskState.ANSWERED, null to AskState.PARTIAL)) {
            val inputs = HygieneInputs(report, listOf(h(1, true, admin = role), h(2, true)), emails, emptyList(), none)
            val no2sv = calm(SecurityAnswers.adminsNo2sv(scan(), inputs))
            assertThat(no2sv.state).isEqualTo(state)
            assertThat(no2sv.sentence).isEqualTo("Google's account report of 16 November 2026 shows no account with an admin role.")
            val who = calm(SecurityAnswers.whoAdmins(scan(), inputs))
            assertThat(who.state).isEqualTo(state)
            assertThat(who.sentence).isEqualTo("Google's account report of 16 November 2026 shows no account with an admin role.")
        }
    }

    @Test
    fun `admins Google said nothing about are unknown, never all of none`() {
        val rows = listOf(h(1, null, admin = true, superAdmin = true), h(2, null, admin = true), h(3, true))
        val a = calm(SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(report, rows, emails, emptyList(), none)))
        assertThat(a.state).isEqualTo(AskState.UNKNOWN)
        assertThat(a.sentence).isEqualTo("Google's report of 16 November 2026 did not say whether the 2 admin accounts use 2-step verification.")
        assertThat(a.notes).doesNotContain("For 2 admin accounts, Google's report did not say.")
        val one = SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(report, listOf(h(1, null, admin = true, superAdmin = true)), emails, emptyList(), none))
        assertThat(one.sentence).isEqualTo("Google's report of 16 November 2026 did not say whether the 1 admin account uses 2-step verification.")
    }

    @Test
    fun `a report with no active account says so, never each of none`() {
        val rows = listOf(h(1, true, admin = true, suspended = true))
        val a = calm(SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(report, rows, emails, emptyList(), none)))
        assertThat(a.notes).contains("Google's report of 16 November 2026 lists no active accounts.")
        assertThat(a.notes.joinToString(" ")).doesNotContain("each").doesNotContain("Across all 0")
    }

    @Test
    fun `the 2-step answer says why Security's admin list is longer`() {
        val rows = listOf(h(1, true, admin = true, superAdmin = true), h(2, false, admin = true, suspended = true))
        val a = SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(report, rows, emails, emptyList(), none))
        assertThat(a.notes).contains("1 suspended or archived account also holds an admin role; it cannot sign in, so it is not counted.")
    }

    // ---- WHO_ADMINS ----

    @Test
    fun `who can administer the domain, the sole super admin's risk in plain words, and its review`() {
        val since = Instant.parse("2026-08-01T08:00:00Z")
        val rows = listOf(h(2, true, admin = true), h(1, true, admin = true, superAdmin = true, signIn = since), h(4, true))
        val sole = finding(FindingKind.SOLE_SUPER_ADMIN, null)
        val role = finding(FindingKind.ADMIN_ROLE, seat(2), details = mapOf("newSinceLastScan" to true, "grantedOn" to "2026-11-18"))
        val soleReview = proposal(ProposalKind.REVIEW, null, listOf(sole), minor = null, about = FindingKind.SOLE_SUPER_ADMIN)
        val a = calm(SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, listOf(sole, role), OpenProposals(listOf(soleReview), listOf(sole, role)))))
        assertThat(a.sentence).isEqualTo("2 accounts hold an admin role, 1 of them super admin (Google's account report of 16 November 2026).")
        assertThat(a.notes).containsExactly("Only one account can administer everything. If it is locked out, Google support is the only way back.")
        assertThat(a.items.map { it.label to it.detail }).containsExactly(
            "admin@example.test" to "super admin · last signed in 1 August 2026",
            "carol@example.test" to "admin role · new since the last scan, given on 18 November 2026",
        )
        assertThat(a.next.map { it.label }).containsExactly("Review", "Open admin roles in the Admin console")
        assertThat(a.next.first().proposalIds).containsExactly(soleReview.id)
    }

    @Test
    fun `with the roles read, each admin names its roles, a group-held role is said, and counts stay the Directory's (rulings 391, 510)`() {
        val since = Instant.parse("2026-08-01T08:00:00Z")
        val rows = listOf(h(2, true, admin = true), h(1, true, admin = true, superAdmin = true, signIn = since), h(3, true), h(4, true, admin = true))
        val group = finding(FindingKind.ADMIN_ROLE_VIA_GROUP, null)
        val groupReview = proposal(ProposalKind.REVIEW, null, listOf(group), minor = null, about = FindingKind.ADMIN_ROLE_VIA_GROUP)
        // erin (seat 3) has an assignment the Directory does not flag: named nowhere here, never counted as an admin.
        val roles = AdminRolesRead(
            mapOf(seat(1) to listOf("Super Admin"), seat(2) to listOf("Help Desk Admin for /Sales, until 4 December 2026"), seat(3) to listOf("Groups Reader")), 2,
            superRoleSeats = setOf(seat(1)),
        )
        val a = calm(SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, listOf(group), OpenProposals(listOf(groupReview), listOf(group)), roles = roles)))
        assertThat(a.sentence).isEqualTo("3 accounts hold an admin role, 1 of them super admin (Google's account report of 16 November 2026).")
        assertThat(a.items.map { it.label to it.detail }).containsExactly(
            "admin@example.test" to "Super Admin · last signed in 1 August 2026",
            "bob@example.test" to "admin role",
            "carol@example.test" to "Help Desk Admin for /Sales, until 4 December 2026",
        )
        assertThat(a.notes).containsExactly("2 groups hold an admin role: everyone in them is an admin, and Radar cannot see who that is.")
        assertThat(a.next.map { it.label }).containsExactly("Review", "Open admin roles in the Admin console")
        assertThat(a.next.first().proposalIds).containsExactly(groupReview.id)

        val noGroup = SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, emptyList(), none, roles = AdminRolesRead(emptyMap(), 0)))
        val unread = SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, emptyList(), none))
        assertThat(noGroup).describedAs("roles read with nothing to add say exactly what the answer said without them").isEqualTo(unread)
        assertThat(SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, listOf(group), OpenProposals(listOf(groupReview), listOf(group)))).next.map { it.label })
            .describedAs("no roles read: no group review is linked").containsExactly("Open admin roles in the Admin console")
    }

    @Test
    fun `a Directory super admin stays labelled so unless a read role is the super admin role, and one group reads as one (review fix 4)`() {
        val rows = listOf(h(1, true, admin = true, superAdmin = true))
        val named = AdminRolesRead(mapOf(seat(1) to listOf("Help Desk Admin")), 1)
        val a = SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, emptyList(), none, roles = named))
        assertThat(a.items.single().detail).isEqualTo("super admin · Help Desk Admin")
        assertThat(a.notes).containsExactly("1 group holds an admin role: everyone in it is an admin, and Radar cannot see who that is.")
        val superNamed = AdminRolesRead(mapOf(seat(1) to listOf("Super Admin")), 0, setOf(seat(1)))
        assertThat(SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, emptyList(), none, roles = superNamed)).items.single().detail).isEqualTo("Super Admin")
    }

    @Test
    fun `a super admin's sign-in date is shown only when Google gave one`() {
        val a = SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, listOf(h(1, true, admin = true, superAdmin = true)), emails, emptyList(), none))
        assertThat(a.items.single().detail).isEqualTo("super admin")
        assertThat(a.sentence).isEqualTo("1 account holds an admin role, 1 of them super admin (Google's account report of 16 November 2026).")
    }

    @Test
    fun `a finding not seen on this scan says nothing about it`() {
        val older = UUID.fromString("00000000-0000-0000-0000-0000000000cc")
        val sole = finding(FindingKind.SOLE_SUPER_ADMIN, null, lastScan = older)
        val role = finding(FindingKind.ADMIN_ROLE, seat(2), details = mapOf("newSinceLastScan" to true), lastScan = older)
        val rows = listOf(h(1, true, admin = true, superAdmin = true), h(2, true, admin = true))
        val a = SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, listOf(sole, role), none))
        assertThat(a.notes).isEmpty()
        assertThat(a.items.map { it.detail }).containsExactly("super admin", "admin role")
    }

    @Test
    fun `suspended admins are not counted, and the answer says why Security lists them`() {
        val rows = listOf(h(1, true, admin = true, superAdmin = true), h(2, true, admin = true, suspended = true))
        val a = SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, emptyList(), none))
        assertThat(a.sentence).isEqualTo("1 account holds an admin role, 1 of them super admin (Google's account report of 16 November 2026).")
        assertThat(a.notes).containsExactly("1 suspended or archived account also holds an admin role; it cannot sign in, so it is not counted.")
    }

    // ---- FORWARDING_OUTSIDE ----

    private val window = ForwardingScanRecord(true, null, Instant.parse("2026-05-23T00:00:00Z"), Instant.parse("2026-11-20T00:00:00Z"))

    @Test
    fun `people forwarding outside the domain, newest first, with their review`() {
        val f = finding(FindingKind.MAIL_FORWARDED_OUTSIDE, seat(4))
        val review = proposal(ProposalKind.REVIEW, seat(4), listOf(f), minor = null, about = FindingKind.MAIL_FORWARDED_OUTSIDE)
        val rows = listOf(
            ForwardingRow("bob@example.test", "agency-outside.example", Instant.parse("2026-11-08T10:00:00Z")),
            ForwardingRow("Bob@example.test", "other.example", Instant.parse("2026-10-01T10:00:00Z")),
        )
        val a = calm(SecurityAnswers.forwardingOutside(scan(), ForwardingInputs(window, rows, mapOf("bob@example.test" to seat(4)), OpenProposals(listOf(review), listOf(f)))))
        assertThat(a.sentence).isEqualTo(
            "1 person turned on automatic forwarding to an address outside your domain since 23 May 2026. The log shows when it was turned on, not whether it is still on.",
        )
        assertThat(a.notes).containsExactly("Mail routing an admin set up is in the admin log: ask \"Was anyone's mail exported, monitored or rerouted?\"")
        assertThat(a.items.map { it.detail }).containsExactly("to agency-outside.example · turned on 8 November 2026", "to other.example · turned on 1 October 2026")
        assertThat(a.items[0].proposalLabel).isEqualTo("Review")
        assertThat(a.next.single().href).isEqualTo("/security#forwarding")
    }

    @Test
    fun `forwarding dates are the UTC days the forwarding card shows`() {
        // The card shows windowStart.slice(0, 10) and turnedOnAt.slice(0, 10): UTC days, not Berlin's.
        val late = window.copy(windowStart = Instant.parse("2026-05-22T23:30:00Z"))
        val rows = listOf(ForwardingRow("bob@example.test", "agency-outside.example", Instant.parse("2026-11-07T23:30:00Z")))
        val a = SecurityAnswers.forwardingOutside(scan(), ForwardingInputs(late, rows, emptyMap(), none))
        assertThat(a.sentence).contains("since 22 May 2026.")
        assertThat(a.items.single().detail).isEqualTo("to agency-outside.example · turned on 7 November 2026")
    }

    @Test
    fun `nobody forwarding is said only from a read log`() {
        val nobody = SecurityAnswers.forwardingOutside(scan(), ForwardingInputs(window, emptyList(), emptyMap(), none))
        assertThat(nobody.state).isEqualTo(AskState.ANSWERED)
        assertThat(nobody.sentence).isEqualTo("Nobody turned on forwarding to an outside address since 23 May 2026.")
        for (record in listOf(null, window.copy(fetched = false, unavailableReason = "HTTP_403"))) {
            val a = calm(SecurityAnswers.forwardingOutside(scan(), ForwardingInputs(record, emptyList(), emptyMap(), none)))
            assertThat(a.state).isEqualTo(AskState.UNKNOWN)
            assertThat(a.sentence).isEqualTo("Radar could not read Google's sign-in log on this scan, so it cannot say whether anyone forwards mail outside your domain.")
        }
    }

    // ---- final review ----

    @Test
    fun `without Google's report date the sentences name no date, never the scan's as Google's (final review 6)`() {
        val undated = report.copy(reportDate = null)
        val rows = listOf(h(1, true, admin = true, superAdmin = true), h(2, false, admin = true), h(3, true))
        val no2sv = calm(SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(undated, rows, emails, emptyList(), none)))
        assertThat(no2sv.sentence).isEqualTo("1 of 2 admin accounts has no 2-step verification (Google's account report).")
        val who = calm(SecurityAnswers.whoAdmins(scan(), HygieneInputs(undated, rows, emails, emptyList(), none)))
        assertThat(who.sentence).isEqualTo("2 accounts hold an admin role, 1 of them super admin (Google's account report).")
        val nobody = SecurityAnswers.whoAdmins(scan(), HygieneInputs(undated, listOf(h(3, true)), emails, emptyList(), none))
        assertThat(nobody.sentence).isEqualTo("Google's account report shows no account with an admin role.")
        val unreported = SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(undated, listOf(h(1, null, admin = true, superAdmin = true)), emails, emptyList(), none))
        assertThat(unreported.sentence).isEqualTo("Google's report did not say whether the 1 admin account uses 2-step verification.")
        val empty = SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(undated, listOf(h(1, true, admin = true, suspended = true)), emails, emptyList(), none))
        assertThat(empty.notes).contains("Google's report lists no active accounts.")
        for (a in listOf(no2sv, who, nobody, unreported, empty)) {
            assertThat(listOf(a.sentence) + a.notes).noneMatch { it.contains("19 November 2026") }
        }
    }

    @Test
    fun `with every admin unreported the answer states no count of admins without it (final review 9)`() {
        val rows = listOf(h(1, null, admin = true, superAdmin = true), h(2, null, admin = true), h(3, false))
        val a = SecurityAnswers.adminsNo2sv(scan(), HygieneInputs(report, rows, emails, emptyList(), none))
        assertThat(a.state).isEqualTo(AskState.UNKNOWN)
        assertThat(a.figures.map { it.source }).noneMatch { it.startsWith("Security, Admins with 2-step verification") }
        assertThat(a.figures.map { it.value }).containsExactly(1L)
    }

    @Test
    fun `who administers says it has not judged the findings before the agent reconciled the scan (final review 3)`() {
        val rows = listOf(h(1, true, admin = true, superAdmin = true), h(2, true, admin = true))
        val a = calm(SecurityAnswers.whoAdmins(scan(), HygieneInputs(report, rows, emails, emptyList(), none, reconciled = false)))
        assertThat(a.state).isEqualTo(AskState.PARTIAL)
        assertThat(a.sentence).isEqualTo("2 accounts hold an admin role, 1 of them super admin (Google's account report of 16 November 2026).")
        assertThat(a.notes).containsExactly(
            "Radar has not finished its checks on this scan yet, so this answer does not say which roles are new or whether one account alone can administer everything; ask again in a minute.",
        )
    }
}

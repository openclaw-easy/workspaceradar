package com.licencereclaim.ask

import com.licencereclaim.adminlog.ChecklistStep
import com.licencereclaim.adminlog.LeaverEntry
import com.licencereclaim.adminlog.LeaverKind
import com.licencereclaim.adminlog.LeaverStep
import com.licencereclaim.adminlog.StepStatus
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.ask.AskFixtures.finding
import com.licencereclaim.ask.AskFixtures.honest
import com.licencereclaim.ask.AskFixtures.proposal
import com.licencereclaim.ask.AskFixtures.row
import com.licencereclaim.ask.AskFixtures.scan
import com.licencereclaim.ask.AskFixtures.seat
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.insight.SeatExplainer
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.AdminLogScanRecord
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class PeopleAnswersTest {
    private val emails = mapOf(seat(1) to "leaver@example.test", seat(2) to "small@example.test", seat(3) to "erin@example.test", seat(4) to "newbie@example.test")
    private val logRead = AdminLogScanRecord(true, null, Instant.parse("2026-11-19T09:00:00Z"), setOf("SUSPEND_USER", "RENAME_USER"), emptySet(), emptySet(), 0)
    private val logUnread = logRead.copy(fetched = false, readEvents = emptySet())
    private val none = OpenProposals(emptyList(), emptyList())

    private fun step(s: LeaverStep, status: StepStatus, vararg lines: String) = ChecklistStep(s, s.name, status, lines.toList())
    private fun entry(n: Int, kind: LeaverKind, seen: Int, unknown: Int = 0, restore: String? = null): LeaverEntry {
        val first = if (kind == LeaverKind.GONE) LeaverStep.DELETED else LeaverStep.SUSPENDED
        val log = listOf(first, LeaverStep.DATA_TRANSFER, LeaverStep.MAIL, LeaverStep.APP_ACCESS).mapIndexed { idx, st ->
            step(st, when { idx < seen -> StepStatus.SEEN; idx < seen + unknown -> StepStatus.UNKNOWN; else -> StepStatus.NOT_SEEN }, "line")
        }
        val extra = restore?.let { listOf(step(LeaverStep.RESTORE_WINDOW, StepStatus.INFO, "Google lets you restore a deleted user for 20 days.", it)) }.orEmpty()
        return LeaverEntry(seat(n), kind, log + extra, logRead = true)
    }

    private val suspendedLeaver = finding(FindingKind.SUSPENDED_STILL_LICENSED, seat(1))
    private val suspendedSmall = finding(FindingKind.SUSPENDED_STILL_LICENSED, seat(2))
    private val gone = finding(FindingKind.USER_GONE, seat(3), details = mapOf("goneAfter" to "2026-11-12", "deletedOn" to "2026-11-19"))

    // ---- LEAVERS ----

    @Test
    fun `leavers, suspended first then gone, each with the log's steps and the restore line`() {
        val release = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(suspendedLeaver), sku = "1010020028")
        val departed = proposal(ProposalKind.REVIEW, seat(3), listOf(gone), minor = null, about = FindingKind.USER_GONE)
        val checklists = mapOf(
            seat(1) to entry(1, LeaverKind.SUSPENDED, seen = 4),
            seat(2) to entry(2, LeaverKind.SUSPENDED, seen = 1, unknown = 1),
            seat(3) to entry(3, LeaverKind.GONE, seen = 1, restore = "Restore by 7 December 2026: 17 days left."),
        )
        val a = PeopleAnswers.leavers(scan(), LeaverInputs(listOf(gone, suspendedSmall, suspendedLeaver), checklists, logRead, emails, hasPrevious = true,
            OpenProposals(listOf(release, departed), listOf(suspendedLeaver, suspendedSmall, gone))))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("3 leavers: 2 suspended and still licensed, 1 gone since the last scan.")
        assertThat(a.items.map { it.label }).containsExactly("leaver@example.test", "small@example.test", "erin@example.test")
        assertThat(a.items[0].detail).isEqualTo("suspended · 4 of 4 steps seen in Google's admin log")
        assertThat(a.items[1].detail).isEqualTo("suspended · 1 of 4 steps seen in Google's admin log; 1 could not be checked")
        assertThat(a.items[2].detail).isEqualTo("deleted on 19 November 2026 · 1 of 4 steps seen in Google's admin log · Restore by 7 December 2026: 17 days left.")
        assertThat(a.items[0].href).isEqualTo("/people#leaver-${seat(1)}")
        assertThat(a.items[0].proposalLabel).isEqualTo("Review the release")
        assertThat(a.items[2].proposalLabel).isEqualTo("Review")
        assertThat(a.next.map { it.label }).containsExactly("Open the leaver checklist", "Review the 1 release")
        assertThat(a.listHref).isEqualTo("/people#leavers")
        assertThat(a.figures.single().value).describedAs("the Leavers checklist's own count").isEqualTo(checklists.size.toLong())
        assertThat(a.figures.single().source).isEqualTo("People, Leavers, scan of 19 November 2026")
    }

    @Test
    fun `without the admin log the leavers are still listed, with no steps, and the answer is partial`() {
        for ((log, note) in listOf(
            null to "Google's admin log was not read on this scan, so the offboarding steps are not shown.",
            logUnread to "Google's admin log could not be read on this scan, so the offboarding steps could not be checked.",
        )) {
            val a = honest(PeopleAnswers.leavers(scan(), LeaverInputs(listOf(suspendedLeaver), emptyMap(), log, emails, true, none)))
            assertThat(a.state).isEqualTo(AskState.PARTIAL)
            assertThat(a.notes).containsExactly(note)
            assertThat(a.items.single().detail).isEqualTo("suspended")
        }
    }

    @Test
    fun `a leaver with no checklist on this scan links nowhere it is not shown`() {
        // No admin_log_scan row: People shows no Leavers section (ruling 267), so neither an anchor nor the checklist is linked.
        val a = PeopleAnswers.leavers(scan(), LeaverInputs(listOf(suspendedLeaver), emptyMap(), null, emails, true, none))
        assertThat(a.items.single().href).isNull()
        assertThat(a.listHref).isNull()
        assertThat(a.next.map { it.label }).doesNotContain("Open the leaver checklist")
        assertThat(a.figures.single().source).isEqualTo("the directory and licences, scan of 19 November 2026")
    }

    @Test
    fun `the approve step holds only the leavers' releases in the tenant's currency`() {
        val eur = proposal(ProposalKind.RELEASE_LICENCE, seat(1), listOf(suspendedLeaver), sku = "1010020028")
        val usd = proposal(ProposalKind.RELEASE_LICENCE, seat(2), listOf(suspendedSmall), sku = "1010020028", currency = Currency.USD)
        val a = PeopleAnswers.leavers(scan(), LeaverInputs(listOf(suspendedLeaver, suspendedSmall), emptyMap(), logRead, emails, true,
            OpenProposals(listOf(eur, usd), listOf(suspendedLeaver, suspendedSmall))))
        assertThat(a.next.single { it.kind == AskStepKind.APPROVE_ALL }.proposalIds).containsExactly(eur.id)
    }

    @Test
    fun `no leaver is a true none, and a first scan says it cannot tell who has gone`() {
        val later = PeopleAnswers.leavers(scan(), LeaverInputs(emptyList(), emptyMap(), logRead, emails, hasPrevious = true, none))
        assertThat(later.state).isEqualTo(AskState.ANSWERED)
        assertThat(later.sentence).isEqualTo("No suspended account still holds a licence, and no account has gone since the last scan.")
        assertThat(later.next.map { it.label }).describedAs("People shows no Leavers section when there is none").containsExactly("See People")
        val first = PeopleAnswers.leavers(scan(), LeaverInputs(emptyList(), emptyMap(), logRead, emails, hasPrevious = false, none))
        assertThat(first.sentence).isEqualTo("No suspended account still holds a licence. This is the first scan, so Radar cannot yet tell who has gone.")
    }

    @Test
    fun `a gone account without a deletion date says when it went`() {
        val g = finding(FindingKind.USER_GONE, seat(3), details = mapOf("goneAfter" to "2026-11-12"))
        val a = PeopleAnswers.leavers(scan(), LeaverInputs(listOf(g), emptyMap(), logRead, emails, true, none))
        assertThat(a.sentence).isEqualTo("1 leaver: 1 gone since the last scan.")
        assertThat(a.items.single().detail).isEqualTo("gone after 12 November 2026")
    }

    @Test
    fun `more leavers than the card shows are counted, never dropped`() {
        val many = (1..7).map { finding(FindingKind.SUSPENDED_STILL_LICENSED, seat(10 + it)) }
        val all = (1..7).associate { seat(10 + it) to "p$it@example.test" }
        val a = PeopleAnswers.leavers(scan(), LeaverInputs(many, emptyMap(), logRead, all, true, none))
        assertThat(a.items).hasSize(5)
        assertThat(a.moreCount).isEqualTo(2)
    }

    // ---- JOINED_LEFT ----

    @Test
    fun `on the first scan there is nothing to compare with yet`() {
        val a = honest(PeopleAnswers.joinedLeft(scan(), JoinedLeftInputs(null, emptyList(), emails, emptyMap(), none)))
        assertThat(a.state).isEqualTo(AskState.NOT_YET)
        assertThat(a.sentence).isEqualTo("This is Radar's first scan of example.test, so there is nothing to compare with yet. Ask again after the next scan.")
    }

    @Test
    fun `who joined and who left since the previous scan, gone first`() {
        val joined = finding(FindingKind.NEW_USER, seat(4))
        val departed = proposal(ProposalKind.REVIEW, seat(3), listOf(gone), minor = null, about = FindingKind.USER_GONE)
        val a = PeopleAnswers.joinedLeft(scan(), JoinedLeftInputs(Instant.parse("2026-11-12T09:00:00Z"), listOf(joined, gone), emails,
            mapOf(seat(4) to Instant.parse("2026-11-14T08:00:00Z")), OpenProposals(listOf(departed), listOf(gone)), checklistSeats = setOf(seat(3))))
        assertThat(a.state).isEqualTo(AskState.ANSWERED)
        assertThat(a.sentence).isEqualTo("Since the scan of 12 November 2026: 1 account joined, 1 account gone.")
        assertThat(a.items.map { it.label to it.detail }).containsExactly(
            "erin@example.test" to "gone, deleted on 19 November 2026",
            "newbie@example.test" to "joined, created 14 November 2026",
        )
        assertThat(a.items[0].proposalLabel).isEqualTo("Review")
        assertThat(a.items[0].href).isEqualTo("/people#leaver-${seat(3)}")

        val noChecklist = PeopleAnswers.joinedLeft(scan(), JoinedLeftInputs(Instant.parse("2026-11-12T09:00:00Z"), listOf(gone), emails, emptyMap(), none))
        assertThat(noChecklist.items.single().href).describedAs("a gone account not on the Leavers checklist has no anchor").isNull()

        val quiet = PeopleAnswers.joinedLeft(scan(), JoinedLeftInputs(Instant.parse("2026-11-12T09:00:00Z"), emptyList(), emails, emptyMap(), none))
        assertThat(quiet.sentence).isEqualTo("Since the scan of 12 November 2026, no account joined or left the directory.")
        val onlyGone = PeopleAnswers.joinedLeft(scan(), JoinedLeftInputs(Instant.parse("2026-11-12T09:00:00Z"), listOf(gone), emails, emptyMap(), none))
        assertThat(onlyGone.sentence).isEqualTo("Since the scan of 12 November 2026: none joined, 1 account gone.")
    }

    @Test
    fun `an account with no address is left out of the count and the list alike, as the Leavers checklist leaves it out`() {
        val joined = finding(FindingKind.NEW_USER, seat(4))
        val unknown = finding(FindingKind.NEW_USER, seat(99))
        val a = PeopleAnswers.joinedLeft(scan(), JoinedLeftInputs(Instant.parse("2026-11-12T09:00:00Z"), listOf(joined, unknown, gone), emails, emptyMap(), none))
        assertThat(a.sentence).isEqualTo("Since the scan of 12 November 2026: 1 account joined, 1 account gone.")
        assertThat(a.items.size + a.moreCount).describedAs("the list is as long as the counts").isEqualTo((a.figures.sumOf { it.value }).toInt())
        assertThat(a.items.map { it.label }).containsExactly("erin@example.test", "newbie@example.test")
    }

    // ---- LAST_LOGIN_WRONG ----

    @Test
    fun `people in use whose last sign-in a login-only tool would misread, with People's own sentence`() {
        val rows = listOf(
            row(5, "dave@example.test", state = DormancyState.ACTIVE, misleading = true),
            row(6, "admin@example.test", state = DormancyState.ACTIVE, misleading = true),
        )
        val a = PeopleAnswers.lastLoginWrong(scan(), rows)
        assertThat(a.sentence).isEqualTo(
            "2 people are in use although their last sign-in is more than 90 days old, or not recorded. Judged by last sign-in alone, as most tools do, they would look inactive.",
        )
        assertThat(a.notes).containsExactly("Radar reads what people do in Gmail, Drive, Chat and mail apps, not only sign-ins.")
        assertThat(a.items.map { it.label }).containsExactly("admin@example.test", "dave@example.test")
        assertThat(a.items[1].detail).isEqualTo(SeatExplainer.explain(rows[0]))
        assertThat(a.listHref).isEqualTo("/people?filter=MISSED_BY_LAST_LOGIN")
        assertThat(PeopleAnswers.lastLoginWrong(scan(), emptyList()).sentence).isEqualTo("Everyone Radar judged active has also signed in within 90 days.")
    }

    // ---- final review ----

    @Test
    fun `no leaver is said only once the agent has reconciled the scan (final review 3)`() {
        val a = honest(PeopleAnswers.leavers(scan(), LeaverInputs(emptyList(), emptyMap(), logRead, emails, true, none, reconciled = false)))
        assertThat(a.state).isEqualTo(AskState.UNKNOWN)
        assertThat(a.sentence).isEqualTo("Radar has not finished its checks on this scan yet; ask again in a minute.")
        assertThat(a.figures).describedAs("no count of none").isEmpty()
    }

    @Test
    fun `suspended licensed accounts with no leaver finding are not called none (final review 3)`() {
        val a = honest(PeopleAnswers.leavers(scan(), LeaverInputs(emptyList(), emptyMap(), logRead, emails, true, none, suspendedLicensed = 2)))
        assertThat(a.state).isEqualTo(AskState.UNKNOWN)
        assertThat(a.sentence).isEqualTo("2 suspended accounts still hold licences, but Radar has not counted them as leavers on this scan, so it cannot say yet who has left.")
        assertThat(a.figures).isEmpty()
        assertThat(a.next.map { it.href }).containsExactly("/people?filter=SUSPENDED_LICENSED")
        val one = PeopleAnswers.leavers(scan(), LeaverInputs(emptyList(), emptyMap(), logRead, emails, false, none, suspendedLicensed = 1))
        assertThat(one.sentence).isEqualTo("1 suspended account still holds a licence, but Radar has not counted it as a leaver on this scan, so it cannot say yet who has left.")
    }

    @Test
    fun `nobody joined or left is said only once the agent has reconciled the scan (final review 3)`() {
        val a = honest(PeopleAnswers.joinedLeft(scan(), JoinedLeftInputs(Instant.parse("2026-11-12T09:00:00Z"), emptyList(), emails, emptyMap(), none, reconciled = false)))
        assertThat(a.state).isEqualTo(AskState.UNKNOWN)
        assertThat(a.sentence).isEqualTo("Radar has not finished its checks on this scan yet; ask again in a minute.")
        assertThat(a.figures).isEmpty()
    }

    @Test
    fun `the last-sign-in count is the list's seatRowCount (final review 7)`() {
        val a = PeopleAnswers.lastLoginWrong(scan(), listOf(row(5, "dave@example.test", state = DormancyState.ACTIVE, misleading = true)), count = 6)
        assertThat(a.sentence).startsWith("6 people are in use")
        assertThat(a.figures.single().value).isEqualTo(6)
    }
}

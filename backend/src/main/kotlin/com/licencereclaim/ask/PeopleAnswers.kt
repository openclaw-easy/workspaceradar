package com.licencereclaim.ask

import com.licencereclaim.adminlog.LeaverEntry
import com.licencereclaim.adminlog.LeaverStep
import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.ProposalText
import com.licencereclaim.insight.SeatExplainer
import com.licencereclaim.persistence.AdminLogScanRecord
import com.licencereclaim.persistence.SeatRow
import java.time.Instant
import java.util.UUID

/**
 * [findings]: `LeaverChecklistService.leaverFindings`; [checklists]: its `forScan`, by seat, which is People's Leavers checklist
 * (none without an `admin_log_scan` row, ruling 267, and then People shows no Leavers section).
 */
data class LeaverInputs(
    val findings: List<Finding>,
    val checklists: Map<UUID, LeaverEntry>,
    val logScan: AdminLogScanRecord?,
    val emails: Map<UUID, String>,
    val hasPrevious: Boolean,
    val proposals: OpenProposals,
    /** The agent's hook reconciled the scan's findings (ruling 349); without it no finding-derived "none" is said. */
    val reconciled: Boolean = true,
    /** People's SUSPENDED_LICENSED `seatRowCount`, read only when no leaver finding exists (ruling 350). */
    val suspendedLicensed: Int = 0,
)

/**
 * [previousStartedAt]: `ScanJobRepository.previousFinished`'s start, null on a first scan; [created]: NEW_USER and USER_GONE
 * findings the scan created. [checklistSeats]: the seats `LeaverChecklistService.forScan` shows on People, which alone get a
 * `#leaver-` link (ruling 322); none by default, so a link never points at a section People does not show.
 */
data class JoinedLeftInputs(
    val previousStartedAt: Instant?,
    val created: List<Finding>,
    val emails: Map<UUID, String>,
    val creationTimes: Map<UUID, Instant>,
    val proposals: OpenProposals,
    val checklistSeats: Set<UUID> = emptySet(),
    /** Ruling 349: the agent's hook reconciled the scan's findings. */
    val reconciled: Boolean = true,
)

/** Spec 2026-11-20 §1.3: who left and what is still to do, who joined or left, and whom last sign-in misreads. Pure. */
object PeopleAnswers {
    const val MISSED_LIST = "/people?filter=MISSED_BY_LAST_LOGIN"
    const val LEAVERS_ANCHOR = "/people#leavers"

    private class Person(val finding: Finding, val seat: UUID, val email: String)

    private fun people(findings: List<Finding>, emails: Map<UUID, String>): List<Person> =
        findings.mapNotNull { f -> f.subjectId?.let { seat -> emails[seat]?.let { Person(f, seat, it) } } }.sortedBy { it.email }

    private fun leaverHref(seat: UUID) = "/people#leaver-$seat"

    fun leavers(s: AskScan, i: LeaverInputs): AskAnswer {
        val q = AskQuestion.LEAVERS
        val all = people(i.findings, i.emails)
        // Ruling 322: People's Leavers section exists only when its checklist does (forScan, rendered only when not empty).
        val shown = i.checklists.isNotEmpty()
        val checklist = if (shown) AskStep(AskStepKind.PEOPLE, AskText.OPEN_LEAVERS, LEAVERS_ANCHOR) else null
        val countFigure = AskAnswers.count(
            all.size, "leaver", "leavers", AskText.source(if (shown) "People, Leavers" else AskText.LEAVER_SOURCE, s.scanOn),
        )
        if (all.isEmpty()) {
            // Ruling 349: the leaver set comes from the findings the agent's hook makes after the scan finishes; none is a true
            // answer only once it has reconciled this scan.
            if (!i.reconciled) return AskAnswers.answer(q, AskState.UNKNOWN, AskText.notReconciled(s.agent), next = listOf(AskStep(AskStepKind.PEOPLE, AskText.SEE_PEOPLE, "/people")))
            // Ruling 350: People lists suspended accounts still licensed that no leaver finding names (used lately, or kept open
            // from an older scan): "No suspended account still holds a licence" would be false.
            if (i.suspendedLicensed > 0) {
                return AskAnswers.answer(
                    q, AskState.UNKNOWN, AskText.suspendedNotLeavers(i.suspendedLicensed, s.agent),
                    next = listOf(AskStep(AskStepKind.PEOPLE, AskText.SEE_IN_PEOPLE, MoneyAnswers.SUSPENDED_LIST)),
                )
            }
            val sentence = if (i.hasPrevious) AskText.NO_LEAVERS else AskText.noLeaversFirstScan(s.agent)
            return AskAnswers.answer(
                q, AskState.ANSWERED, sentence, figures = listOf(countFigure), next = listOf(AskStep(AskStepKind.PEOPLE, AskText.SEE_PEOPLE, "/people")),
            )
        }
        val suspended = all.filter { it.finding.kind == FindingKind.SUSPENDED_STILL_LICENSED }
        val gone = all.filter { it.finding.kind == FindingKind.USER_GONE }
        val log = i.logScan
        val logUnread = log == null || log.wholeLogUnread
        val notes = listOfNotNull(
            when {
                log == null -> AskText.LEAVERS_LOG_NOT_READ
                log.wholeLogUnread -> AskText.LEAVERS_LOG_UNREAD
                else -> null
            },
        )
        fun summary(seat: UUID): String? = if (logUnread) null else i.checklists[seat]?.summary?.let(AskText::leaverSummary)
        fun href(seat: UUID): String? = if (seat in i.checklists) leaverHref(seat) else null
        val items = suspended.map { p ->
            // Ruling 302: the Workspace release, else the Archived User review.
            val release = i.proposals.idleRelease(p.seat)
            val archive = if (release == null) i.proposals.archivedUserReview(p.seat) else null
            AskItem(
                label = p.email, detail = listOfNotNull(AskText.SUSPENDED, summary(p.seat)).joinToString(" · "), seatId = p.seat,
                href = href(p.seat), proposalId = (release ?: archive)?.id,
                proposalLabel = when {
                    release != null -> AskText.REVIEW_RELEASE
                    archive != null -> AskText.ARCHIVED_USER_INSTEAD
                    else -> null
                },
            )
        } + gone.map { p ->
            val deleted = ProposalText.detailDate(p.finding, "deletedOn")
            val whenGone = deleted?.let(AskText::deletedOn) ?: ProposalText.goneAfter(p.finding)?.let(AskText::goneAfter) ?: AskText.GONE
            // The restore countdown line ("Restore by {E}: {N} days left." or a variant), the step's second line.
            val restore = i.checklists[p.seat]?.steps?.firstOrNull { it.step == LeaverStep.RESTORE_WINDOW }?.lines?.getOrNull(1)
            val review = i.proposals.review(p.seat, FindingKind.USER_GONE)
            AskItem(
                label = p.email, detail = listOfNotNull(whenGone, summary(p.seat), restore).joinToString(" · "), seatId = p.seat,
                href = href(p.seat), proposalId = review?.id, proposalLabel = review?.let { AskText.REVIEW },
            )
        }
        val seats = suspended.map { it.seat }.toSet()
        val releases = AskAnswers.inCurrency(i.proposals.idleReleases().filter { it.subjectId in seats }, s)
        return AskAnswers.answer(
            q, if (logUnread) AskState.PARTIAL else AskState.ANSWERED, AskText.leavers(all.size, suspended.size, gone.size), notes,
            listOf(countFigure), items, if (shown) LEAVERS_ANCHOR else null, if (shown) AskText.OPEN_LEAVERS else null,
            listOf(checklist, AskAnswers.approveStep(releases, s)),
        )
    }

    fun joinedLeft(s: AskScan, i: JoinedLeftInputs): AskAnswer {
        val q = AskQuestion.JOINED_LEFT
        val seePeople = AskStep(AskStepKind.PEOPLE, AskText.SEE_PEOPLE, "/people")
        val previous = i.previousStartedAt ?: return AskAnswers.answer(q, AskState.NOT_YET, AskText.firstScan(s.agent, s.domain), next = listOf(seePeople))
        // Ruling 349: no account joined or left is said only once the agent's hook has reconciled this scan.
        if (i.created.isEmpty() && !i.reconciled) return AskAnswers.answer(q, AskState.UNKNOWN, AskText.notReconciled(s.agent), next = listOf(seePeople))
        val gone = people(i.created.filter { it.kind == FindingKind.USER_GONE }, i.emails)
        val joined = people(i.created.filter { it.kind == FindingKind.NEW_USER }, i.emails)
        val source = AskText.source("the directory", s.scanOn)
        val items = gone.map { p ->
            val review = i.proposals.review(p.seat, FindingKind.USER_GONE)
            AskItem(
                label = p.email, detail = AskText.goneItem(ProposalText.detailDate(p.finding, "deletedOn")), seatId = p.seat,
                href = if (p.seat in i.checklistSeats) leaverHref(p.seat) else null, proposalId = review?.id, proposalLabel = review?.let { AskText.REVIEW },
            )
        } + joined.map { p ->
            AskItem(label = p.email, detail = AskText.joinedItem(i.creationTimes[p.seat]?.atZone(s.zone)?.toLocalDate()), seatId = p.seat)
        }
        return AskAnswers.answer(
            q, AskState.ANSWERED, AskText.joinedLeft(previous.atZone(s.zone).toLocalDate(), joined.size, gone.size),
            figures = listOf(AskAnswers.count(joined.size, "account joined", "accounts joined", source), AskAnswers.count(gone.size, "account gone", "accounts gone", source)),
            items = items, listHref = "/people", listLabel = AskText.SEE_PEOPLE, next = listOf(seePeople),
        )
    }

    /** [rows]: every row of People's `MISSED_BY_LAST_LOGIN` filter on the scan (all of them, not a page: the count is theirs). */
    fun lastLoginWrong(s: AskScan, rows: List<SeatRow>, count: Int = rows.size): AskAnswer {
        val q = AskQuestion.LAST_LOGIN_WRONG
        val seeThem = AskStep(AskStepKind.PEOPLE, AskText.SEE_IN_PEOPLE, MISSED_LIST)
        // Ruling 354: [count] is the filter's seatRowCount, the list's own number even past AskService.ALL_ROWS.
        val countFigure = AskAnswers.count(count, "person", "people", AskText.source("People, In use, but not signed in recently", s.scanOn))
        if (count == 0) return AskAnswers.answer(q, AskState.ANSWERED, AskText.allSignedIn(s.agent, s.thresholdDays), figures = listOf(countFigure), next = listOf(seeThem))
        val items = rows.sortedBy { it.primaryEmail }.map { AskItem(label = it.primaryEmail, detail = SeatExplainer.explain(it), seatId = it.seatId) }
        return AskAnswers.answer(
            q, AskState.ANSWERED, AskText.lastLoginWrong(count, s.thresholdDays), listOf(AskText.readsMore(s.agent)), listOf(countFigure),
            items, MISSED_LIST, AskText.SEE_IN_PEOPLE, listOf(seeThem),
        )
    }
}

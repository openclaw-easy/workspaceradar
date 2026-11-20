package com.licencereclaim.ask

import com.licencereclaim.agent.BriefingFactsBuilder
import com.licencereclaim.agent.Finding
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.persistence.SeatRow
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsSummary
import com.licencereclaim.savings.UnassignedRealisation
import com.licencereclaim.savings.UnassignedSeats
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** [summary]: `SavingsReader.read(...).summary`; [ignored]: `BriefingFactsBuilder.idleIgnored`; [rows]: People's IDLE filter. */
data class SavingsInputs(val summary: SavingsSummary?, val ignored: Int, val rows: List<SeatRow>, val proposals: OpenProposals)

/**
 * [rows]: People's SUSPENDED_LICENSED filter; [lines]: the scan's savings lines, priced as stored. [count]: the filter's
 * `seatRowCount`, the number the list shows; [leaversShown]: People renders its Leavers section on the scan (ruling 322).
 */
data class SuspendedInputs(
    val rows: List<SeatRow>,
    val lines: List<PricedLicence>,
    val skuNames: Map<String, String>,
    val proposals: OpenProposals,
    val count: Int = rows.size,
    val leaversShown: Boolean = false,
)

/** [rows]: People's NEVER_USED filter; [findings]: open NEVER_USED_LICENCE findings last seen on the scan; [count]: the filter's `seatRowCount`. */
data class NeverUsedInputs(
    val rows: List<SeatRow>,
    val firstSeen: Map<Pair<UUID, String>, Instant>,
    val neverUsedSkus: Map<UUID, Set<String>>,
    val evidenceComplete: Boolean,
    val findings: List<Finding>,
    val skuNames: Map<String, String>,
    val count: Int = rows.size,
)

/** Spec 2026-11-20 §1.2, the money questions answered from the screens' own readers. Pure. */
object MoneyAnswers {
    const val IDLE_LIST = "/people?filter=IDLE"
    const val SUSPENDED_LIST = "/people?filter=SUSPENDED_LICENSED"
    const val NEVER_USED_LIST = "/people?filter=NEVER_USED"
    const val LICENCES_SETTINGS = "/settings#licences"
    const val RENEWAL_PLAN = "/home#renewal-plan"
    const val PLAN_SETTINGS = "/settings#plan"
    /** The licence half of never-used, as `ScanResultRepository.NEVER_USED_LICENCE` bounds it (720 hours). */
    val NEVER_USED_WATCH: Duration = Duration.ofHours(720)

    private val byFigureThenAddress = compareByDescending<SeatRow> { it.monthlyAmountMinor ?: -1L }.thenBy { it.primaryEmail }

    /** The declared renewal date, only when it is today or later: a passed date is no date (ruling 307). */
    private fun upcomingRenewal(s: AskScan): LocalDate? = s.renewalDate?.takeIf { !it.isBefore(s.today) }

    fun savingsWhen(s: AskScan, i: SavingsInputs): AskAnswer {
        val q = AskQuestion.SAVINGS_WHEN
        val summary = i.summary ?: return AskAnswers.unjudgeable(q, s)
        val idle = BriefingFactsBuilder.idleAmount(summary)
        val count = idle.count
        val unjudged = summary.unknownSeatCount
        val minor = idle.monthlyMinor
        val renewal = upcomingRenewal(s)
        val parts = if (minor == null) emptyMap() else summary.byProvenance
            .mapNotNull { (p, m) -> AskAnswers.provenanceOf(p)?.let { it to m.minorUnits } }.filter { it.second > 0 }.toMap()
        val figures = listOfNotNull(
            AskAnswers.count(count, "seat", "seats", AskText.source("People, Idle", s.scanOn)),
            // The summary's own currency: its amounts are in it (ruling 309).
            AskAnswers.money(parts, summary.currency, AskText.source("the idle figure", s.scanOn)),
        )
        val notes = mutableListOf<String>()
        val sentence = when {
            count == 0 && unjudged == 0 -> AskText.NO_IDLE_SEAT
            count == 0 -> AskText.noIdleAmongJudged(s.agent)
            minor == null -> AskText.idleUnpriced(count, s.agent)
            else -> {
                notes += AskText.savingsWhen(s.planType, renewal, s.agent)
                if (idle.unpricedCount > 0) notes += AskText.idleUnpricedPart(idle.unpricedCount)
                AskText.idleCost(count, AskText.money(minor, summary.currency), AskText.prov(parts.keys))
            }
        }
        if (count > 0 && i.ignored > 0) notes += AskText.idleIgnored(i.ignored, s.agent)
        if (unjudged > 0) notes += AskText.unjudged(unjudged)
        val items = i.rows.sortedWith(byFigureThenAddress).map { r ->
            val p = i.proposals.idleRelease(r.seatId)
            val why = if (r.suspended) AskText.SUSPENDED else r.daysInactive?.let(AskText::noActivityFor)
            AskItem(
                label = r.primaryEmail,
                detail = listOfNotNull(r.monthlyAmountMinor?.let { AskText.seatPerMonth(it, s.currency, r.unpricedSkuCount) } ?: AskText.NO_PRICE_KNOWN, why)
                    .joinToString(" · "),
                seatId = r.seatId, proposalId = p?.id, proposalLabel = p?.let { AskText.REVIEW_RELEASE },
            )
        }
        // Ruling 307: the renewal plan has its anchor only when READY, which a passed renewal date is not; the same check as the note.
        val plan = if (s.planType == PlanType.ANNUAL_COMMITMENT && renewal != null) {
            AskStep(AskStepKind.HOME, AskText.SEE_RENEWAL_PLAN, RENEWAL_PLAN)
        } else {
            AskStep(AskStepKind.SETTINGS, AskText.SET_PLAN, PLAN_SETTINGS)
        }
        return AskAnswers.answer(
            q, if (unjudged > 0) AskState.PARTIAL else AskState.ANSWERED, sentence, notes, figures, items, IDLE_LIST, AskText.SEE_IDLE,
            listOf(AskAnswers.approveStep(AskAnswers.inCurrency(i.proposals.idleReleases(), s), s), AskStep(AskStepKind.PEOPLE, AskText.SEE_IDLE, IDLE_LIST), plan),
        )
    }

    fun suspendedLicensed(s: AskScan, i: SuspendedInputs): AskAnswer {
        val q = AskQuestion.SUSPENDED_LICENSED
        val people = AskStep(AskStepKind.PEOPLE, AskText.SEE_IN_PEOPLE, SUSPENDED_LIST)
        // Ruling 354: the list's own count (seatRowCount), so the number is the list's even past AskService.ALL_ROWS.
        val count = i.count
        val countFigure = AskAnswers.count(count, "account", "accounts", AskText.source("People, Suspended, still licensed", s.scanOn))
        if (count == 0) return AskAnswers.answer(q, AskState.ANSWERED, AskText.NO_SUSPENDED_LICENSED, figures = listOf(countFigure), next = listOf(people))
        val seats = i.rows.map { it.seatId }.toSet()
        // A list cut short would make a part sum read as the whole: no sum then.
        val parts = if (i.rows.size < count) emptyMap() else AskAnswers.parts(
            i.lines.filter { it.seatId in seats }.map { AskAnswers.Priced(it.monthlyAmount?.minorUnits, it.monthlyAmount?.currency, it.provenance) },
            s.currency,
        )
        val notes = mutableListOf<String>()
        // Ruling 309: an account used lately has no savings line, so the figure covers only the others, and says so.
        val used = i.rows.count { it.state == DormancyState.ACTIVE }
        if (parts.isNotEmpty()) {
            val money = AskText.money(parts.values.sum(), s.currency)
            notes += if (used > 0) AskText.notUsedLatelyCost(count - used, money, AskText.prov(parts.keys)) else AskText.together(count, money, AskText.prov(parts.keys))
        }
        if (used > 0) notes += AskText.suspendedUsed(used, s.thresholdDays, s.agent, outOfFigure = parts.isNotEmpty())
        val unpriced = i.rows.count { it.unpricedSkuCount > 0 }
        if (unpriced > 0) notes += AskText.holdUnpriced(unpriced)
        val items = i.rows.sortedWith(byFigureThenAddress).map { r ->
            // Ruling 302: its Workspace release, else its Archived User review.
            val release = i.proposals.idleRelease(r.seatId)
            val archive = if (release == null) i.proposals.archivedUserReview(r.seatId) else null
            AskItem(
                label = r.primaryEmail,
                detail = listOfNotNull(
                    r.skuIds.joinToString(", ") { i.skuNames[it] ?: it }.ifEmpty { null },
                    r.monthlyAmountMinor?.let { AskText.seatPerMonth(it, s.currency, r.unpricedSkuCount) },
                    if (r.state == DormancyState.ACTIVE) AskText.usedInLast(s.thresholdDays) else null,
                ).joinToString(" · "),
                seatId = r.seatId,
                proposalId = (release ?: archive)?.id,
                proposalLabel = when {
                    release != null -> AskText.REVIEW_RELEASE
                    archive != null -> AskText.ARCHIVED_USER_INSTEAD
                    else -> null
                },
            )
        }
        // Every Workspace release on these seats (a seat may hold two), as SAVINGS_WHEN's button counts them.
        val releases = AskAnswers.inCurrency(i.proposals.idleReleases().filter { it.subjectId in seats }, s)
        return AskAnswers.answer(
            q, AskState.ANSWERED, AskText.suspendedHold(count), notes,
            listOfNotNull(countFigure, AskAnswers.money(parts, s.currency, AskText.source("People, Suspended, still licensed", s.scanOn))),
            items, SUSPENDED_LIST, AskText.SEE_IN_PEOPLE,
            // Ruling 351: the checklist only where People renders its Leavers section (ruling 322's condition).
            listOf(AskAnswers.approveStep(releases, s), if (i.leaversShown) AskStep(AskStepKind.PEOPLE, AskText.OPEN_LEAVERS, PeopleAnswers.LEAVERS_ANCHOR) else null, people),
        )
    }

    fun neverUsed(s: AskScan, i: NeverUsedInputs): AskAnswer {
        val q = AskQuestion.NEVER_USED
        val people = AskStep(AskStepKind.PEOPLE, AskText.SEE_IN_PEOPLE, NEVER_USED_LIST)
        // NOT_YET: no (seat, SKU) on the scan was first seen NEVER_USED_WATCH or more before it started (the SQL's own bound).
        val earliest = i.firstSeen.values.minOrNull()
        if (earliest != null && earliest.isAfter(s.startedAt.minus(NEVER_USED_WATCH))) {
            val d = earliest.atZone(s.zone).toLocalDate()
            return AskAnswers.answer(q, AskState.NOT_YET, AskText.neverUsedNotYet(s.agent, d, d.plusDays(30)), next = listOf(people))
        }
        if (!i.evidenceComplete) return AskAnswers.answer(q, AskState.UNKNOWN, AskText.neverUsedUnknown(s.agent), next = listOf(people))
        val count = i.count
        val countFigure = AskAnswers.count(count, "account", "accounts", AskText.source("People, Never used", s.scanOn))
        if (count == 0) {
            // Ruling 347: said of the accounts in use only, with where idle ones are counted.
            return AskAnswers.answer(
                q, AskState.ANSWERED, AskText.neverUsedNone(s.agent), listOf(AskText.idleInstead(s.thresholdDays)), listOf(countFigure), next = listOf(people),
            )
        }
        val notes = mutableListOf<String>()
        // Ruling 348: the figure covers the listed (seat, SKU) licences, and says which; a list cut short (ruling 354) has no sum.
        val parts = if (i.rows.size < count) emptyMap() else neverUsedMoney(s, i, notes)
        val never = i.rows.count { it.neverSignedIn }
        if (never > 0) notes += AskText.neverSignedIn(never)
        notes += AskText.idleInstead(s.thresholdDays)
        val items = i.rows.sortedBy { it.primaryEmail }.map { r ->
            val skus = i.neverUsedSkus[r.seatId].orEmpty().sorted()
            val since = skus.mapNotNull { i.firstSeen[r.seatId to it] }.minOrNull()?.atZone(s.zone)?.toLocalDate()
            AskItem(
                label = r.primaryEmail,
                detail = listOfNotNull(
                    skus.joinToString(", ") { i.skuNames[it] ?: it }.ifEmpty { null },
                    since?.let(AskText::licensedSince),
                    if (r.neverSignedIn) AskText.NEVER_SIGNED_IN_ITEM else null,
                ).joinToString(" · "),
                seatId = r.seatId,
            )
        }
        return AskAnswers.answer(
            q, AskState.ANSWERED, AskText.neverUsedSome(count, s.agent), notes,
            listOfNotNull(countFigure, AskAnswers.money(parts, s.currency, AskText.source("the never-used findings", s.scanOn))),
            items, NEVER_USED_LIST, AskText.SEE_IN_PEOPLE, listOf(people),
        )
    }

    /** The listed licences' sum in the tenant's currency, adding to [notes] what it covers when that is not every licence listed. */
    private fun neverUsedMoney(s: AskScan, i: NeverUsedInputs, notes: MutableList<String>): Map<AskProvenance, Long> {
        val listed = i.rows.flatMap { r -> i.neverUsedSkus[r.seatId].orEmpty().map { r.seatId to it } }.toSet()
        val byLicence = i.findings.mapNotNull { f -> f.subjectId?.let { seat -> f.skuId?.let { sku -> (seat to sku) to f } } }
            .filter { it.first in listed }.toMap()
        val priced = byLicence.values.filter { it.monthlyMinor != null && it.currency != null && AskAnswers.provenanceOf(it.provenance) != null }
        val (home, foreign) = priced.partition { it.currency == s.currency }
        val parts = AskAnswers.parts(home.map { AskAnswers.Priced(it.monthlyMinor, it.currency, it.provenance) }, s.currency)
        // A listed licence with no finding on the scan, or one with no price, has no known price here.
        val unpriced = listed.size - home.size - foreign.size
        if (parts.isNotEmpty()) {
            val money = AskText.money(parts.values.sum(), s.currency)
            notes += if (unpriced == 0 && foreign.isEmpty()) AskText.monthly(money, AskText.prov(parts.keys)) else AskText.pricedLicencesCost(home.size, money, AskText.prov(parts.keys))
            if (unpriced > 0) notes += AskText.unassignedUnpriced(unpriced)
        } else if (unpriced > 0) {
            notes += AskText.neverUsedUnpriced(unpriced, s.agent)
        }
        if (foreign.isNotEmpty()) notes += AskText.otherCurrency(foreign.size, foreign.mapNotNull { it.currency }.distinct().sortedBy { it.name }, s.currency, s.agent)
        return parts
    }

    fun paidUnassigned(s: AskScan, u: UnassignedSeats): AskAnswer {
        val q = AskQuestion.PAID_UNASSIGNED
        if (u.lines.isEmpty()) {
            return AskAnswers.answer(q, AskState.NOT_YET, AskText.unassignedNotYet(s.agent), next = listOf(AskStep(AskStepKind.SETTINGS, AskText.ENTER_SEATS, LICENCES_SETTINGS)))
        }
        val unassigned = u.unassignedSeats
        val paid = u.lines.sumOf { it.committed }
        val held = u.lines.sumOf { it.assigned }
        val parts = u.byProvenance.mapNotNull { (p, m) -> AskAnswers.provenanceOf(p)?.let { it to m } }.toMap()
        val money = u.monthlyMinor?.let { AskText.money(it, s.currency) }
        val notes = mutableListOf<String>()
        val sentence = when {
            unassigned == 0 -> AskText.allAssigned(paid, held)
            u.realisation == UnassignedRealisation.NOT_BILLED -> {
                notes += AskText.NOT_BILLED
                AskText.assignedToNoOne(unassigned, paid = false)
            }
            u.realisation == UnassignedRealisation.AT_RENEWAL && money != null ->
                AskText.atRenewal(unassigned, money, AskText.prov(parts.keys), upcomingRenewal(s))
            u.realisation == UnassignedRealisation.AT_RENEWAL -> AskText.assignedToNoOne(unassigned, paid = true)
            else -> AskText.dependsOnPlan(unassigned, money, AskText.prov(parts.keys))
        }
        if (unassigned > 0 && u.realisation != UnassignedRealisation.NOT_BILLED && u.unpricedSkuCount > 0) notes += AskText.unassignedUnpriced(u.unpricedSkuCount)
        notes += AskText.ADDONS_NOT_COMPARED
        val declared = AskText.source("Settings, seats you pay for", s.scanOn)
        val figures = listOfNotNull(
            AskAnswers.count(paid, "licence paid for", "licences paid for", declared, AskProvenance.ADMIN_DECLARED),
            AskAnswers.count(held, "licence assigned", "licences assigned", AskText.source("Google's licence assignments", s.scanOn)),
            AskAnswers.money(parts, s.currency, declared),
        )
        val items = u.lines.sortedBy { it.skuName }.map { AskItem(label = AskText.unassignedLine(it.skuName, it.committed, it.assigned)) }
        return AskAnswers.answer(
            q, AskState.ANSWERED, sentence, notes, figures, items, LICENCES_SETTINGS, AskText.CHECK_SEAT_COUNTS,
            listOf(AskStep(AskStepKind.SETTINGS, AskText.CHECK_SEAT_COUNTS, LICENCES_SETTINGS)),
        )
    }
}

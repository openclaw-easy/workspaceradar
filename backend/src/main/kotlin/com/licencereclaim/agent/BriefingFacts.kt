package com.licencereclaim.agent

import com.licencereclaim.history.ChangeSet
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsSummary
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

enum class BriefingPart { NUMBER, CHANGES, PROPOSE, WATCH }

/** A counted, priced group: how many, what a month, how many unpriced, whether a list price fed it. */
data class BriefingAmount(val count: Int, val monthlyMinor: Long?, val unpricedCount: Int, val estimated: Boolean) {
    val empty: Boolean get() = count == 0
    companion object { val NONE = BriefingAmount(0, null, 0, false) }
}

/** One proposal line. Names nobody: [description] is built from kind, SKU name and days, never from an address. */
data class BriefingProposal(
    val id: UUID,
    val kind: ProposalKind,
    val skuName: String?,
    val monthlyMinor: Long?,
    val realisable: Realisable,
    val daysInactive: Int?,
    val description: String,
)

data class BriefingChanges(
    val becameDormant: BriefingAmount,
    val returnedToActivity: Int,
    val released: BriefingAmount,
    val newUsers: Int,
    val usersGone: Int,
    val newAdminRoles: Int,
    val newOutsideForwarding: Int,
) {
    val empty: Boolean get() = becameDormant.empty && returnedToActivity == 0 && released.empty && newUsers == 0 && usersGone == 0 && newAdminRoles == 0 && newOutsideForwarding == 0
}

data class BriefingWatch(
    val atRiskBeforeRenewal: BriefingAmount,
    val neverUsedInGrace: Int,
    val withoutTwoSv: Int,
    val adminRoles: Int,
    val daysToRenewal: Long?,
) {
    val empty: Boolean get() = atRiskBeforeRenewal.empty && neverUsedInGrace == 0 && withoutTwoSv == 0 && adminRoles == 0
}

/**
 * What one briefing says (spec §3.1), frozen when queued. Counts, figures, kinds and dates only.
 * No field may ever hold an email, a Google id, an org unit or a seat id: `BriefingPrivacyTest`
 * serialises it and looks. Seat labels for the names-in-email mode travel beside it, never in it.
 */
data class BriefingFacts(
    val primaryDomain: String,
    val currency: Currency,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val scanOn: LocalDate,
    val previousScanOn: LocalDate?,
    val thresholdDays: Int,
    /** The dashboard's idle figure, read from the savings summary so the two can never disagree. */
    val idle: BriefingAmount,
    /** Idle findings the admin snoozed or ignored: part of [idle] (the dashboard counts them), not of what we nag about. */
    val idleIgnored: Int,
    val realisableNowMinor: Long?,
    val realisableAtRenewalMinor: Long?,
    val figureEstimated: Boolean,
    val changes: BriefingChanges,
    /** The biggest [BriefingFactsBuilder.MAX_PROPOSALS] open proposals: the lines the email lists. */
    val proposals: List<BriefingProposal>,
    /** Every open proposal, of which [proposals] are the first: what the headline and the lead count. */
    val openProposalCount: Int,
    val watch: BriefingWatch,
    val sample: Boolean,
    /** Seats the scan could not judge (the dashboard's "could not judge"): in no figure. */
    val unknownSeats: Int = 0,
    /** Seats judged, but on incomplete evidence. Never one of [unknownSeats], so the two add up. */
    val degradedSeats: Int = 0,
    /** Of [idle], the seats that are suspended: idle because of that, whether or not anyone used them lately. */
    val idleSuspended: Int = 0,
) {
    val realisableAtRenewalOnly: Boolean get() = planType != PlanType.FLEXIBLE

    /** The scan left seats unjudged or judged on incomplete evidence: nothing may be called clear. */
    val partlyJudged: Boolean get() = unknownSeats > 0 || degradedSeats > 0

    /**
     * What the model writes from, and what its cached words are keyed on: everything but the
     * proposal list, the open proposal count and the ignored count. Those move with every decision the admin makes, so
     * keying the model's text on them would call the model again for each click. The PROPOSE lead
     * and the ignored clause are the template's, added by code ([BriefingTemplate.complete]).
     */
    fun stable(): BriefingFacts = copy(proposals = emptyList(), openProposalCount = 0, idleIgnored = 0)

    fun parts(): List<BriefingPart> = buildList {
        if (!idle.empty) add(BriefingPart.NUMBER)
        if (!changes.empty) add(BriefingPart.CHANGES)
        if (proposals.isNotEmpty()) add(BriefingPart.PROPOSE)
        if (!watch.empty) add(BriefingPart.WATCH)
    }
}

data class BriefingInputs(
    val primaryDomain: String,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val summary: SavingsSummary,
    val scanStartedAt: java.time.Instant,
    val thresholdDays: Int,
    val zone: ZoneId,
    val openFindings: List<Finding>,
    val openProposals: List<Proposal>,
    val skuNames: Map<String, String>,
    /** Findings this scan created, for the changes part. */
    val createdThisScan: List<Finding>,
    val latestChange: ChangeSet?,
    val today: LocalDate,
    val sample: Boolean,
)

/** Pure. Builds the facts from stored findings, proposals and the scan's savings summary. */
object BriefingFactsBuilder {
    const val MAX_PROPOSALS = 5

    fun build(i: BriefingInputs): BriefingFacts {
        val open = i.openFindings.filter { it.adminState == AdminState.OPEN }
        val idleIgnored = i.openFindings.count { it.kind in FindingKind.IDLE_KINDS && it.adminState != AdminState.OPEN }
        val listPrice = i.summary.byProvenance[PriceProvenance.LIST_PRICE_ESTIMATE]
        val change = i.latestChange
        // A changed threshold makes the two scans' verdicts incomparable: no dormancy transitions. Releases still stand.
        val transitions = change?.takeIf { !it.thresholdChanged }
        val dormantSeats = transitions?.becameDormant?.toSet().orEmpty()
        val dormantLines = transitions?.to?.costBySeatSku.orEmpty().filterKeys { (seat, _) -> seat in dormantSeats }
        val unpricedDormantSeats = dormantLines.filterValues { it.monthlyMinor == null }.keys.map { it.first }.toSet().size
        val ranked = i.openProposals
            .sortedWith(compareByDescending<Proposal> { it.monthlyMinor ?: -1L }.thenBy { it.createdAt })
        val proposals = ranked.take(MAX_PROPOSALS)
            .map { p ->
                val days = (i.openFindings.firstOrNull { it.id in p.findingIds }?.details?.get("daysInactive") as? Number)?.toInt()
                val sku = p.skuId?.let { i.skuNames[it] }
                BriefingProposal(p.id, p.kind, sku, p.monthlyMinor, p.realisable, days, describe(p.kind, sku, days))
            }
        return BriefingFacts(
            primaryDomain = i.primaryDomain,
            currency = i.summary.currency,
            planType = i.planType,
            renewalDate = i.renewalDate,
            scanOn = i.scanStartedAt.atZone(i.zone).toLocalDate(),
            previousScanOn = change?.from?.startedAt?.atZone(i.zone)?.toLocalDate(),
            thresholdDays = i.thresholdDays,
            idle = BriefingAmount(
                count = i.summary.dormantSeatCount,
                monthlyMinor = (i.summary.realisableNow ?: i.summary.realisableAtRenewal)?.minorUnits,
                unpricedCount = i.summary.unpricedDormantSeatCount,
                estimated = (listPrice?.minorUnits ?: 0) > 0,
            ),
            idleIgnored = idleIgnored,
            realisableNowMinor = i.summary.realisableNow?.minorUnits,
            realisableAtRenewalMinor = i.summary.realisableAtRenewal?.minorUnits,
            figureEstimated = listPrice != null && listPrice.minorUnits > 0,
            changes = BriefingChanges(
                becameDormant = BriefingAmount(
                    dormantSeats.size,
                    dormantLines.values.mapNotNull { it.monthlyMinor }.takeIf { it.isNotEmpty() }?.sum(),
                    unpricedDormantSeats,
                    dormantLines.values.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE },
                ),
                returnedToActivity = transitions?.returnedToActivity?.size ?: 0,
                released = BriefingAmount(
                    change?.released?.size ?: 0,
                    change?.released?.mapNotNull { it.monthlyMinor }?.takeIf { it.isNotEmpty() }?.sum(),
                    change?.released?.filter { it.monthlyMinor == null }?.map { it.seatId }?.toSet()?.size ?: 0,
                    change?.released?.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE } ?: false,
                ),
                newUsers = i.createdThisScan.count { it.kind == FindingKind.NEW_USER },
                usersGone = i.createdThisScan.count { it.kind == FindingKind.USER_GONE },
                // "New" only where the previous scan could see the situation and did not ([FindingProducers]):
                // a finding row created now may only mean the first scan, or a first one that could read it.
                newAdminRoles = i.createdThisScan.count { it.kind == FindingKind.ADMIN_ROLE && it.newSinceLastScan },
                newOutsideForwarding = i.createdThisScan.count { it.kind == FindingKind.MAIL_FORWARDED_OUTSIDE && it.newSinceLastScan },
            ),
            proposals = proposals,
            openProposalCount = ranked.size,
            watch = BriefingWatch(
                atRiskBeforeRenewal = amount(open.filter { it.kind == FindingKind.AT_RISK_BEFORE_RENEWAL }),
                neverUsedInGrace = open.count { it.kind == FindingKind.NEVER_USED_LICENCE },
                withoutTwoSv = open.count { it.kind == FindingKind.NO_2SV },
                adminRoles = open.count { it.kind == FindingKind.ADMIN_ROLE },
                daysToRenewal = i.renewalDate?.let { java.time.temporal.ChronoUnit.DAYS.between(i.today, it) }?.takeIf { it >= 0 },
            ),
            sample = i.sample,
        )
    }

    private val Finding.newSinceLastScan: Boolean get() = details["newSinceLastScan"] == true

    private fun amount(fs: List<Finding>) = BriefingAmount(
        count = fs.size,
        monthlyMinor = fs.mapNotNull { it.monthlyMinor }.takeIf { it.isNotEmpty() }?.sum(),
        unpricedCount = fs.count { it.monthlyMinor == null },
        estimated = fs.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE },
    )

    /** "1 Business Standard seat, no activity for 94 days": never an address. */
    fun describe(kind: ProposalKind, skuName: String?, days: Int?): String = when (kind) {
        ProposalKind.RELEASE_LICENCE -> "Release a ${skuName?.let { "$it licence" } ?: "licence"}" + (days?.let { " on a seat with no activity for $it days" } ?: "")
        ProposalKind.SUSPEND_USER -> "Suspend an account" + (days?.let { " with no activity for $it days" } ?: "")
        ProposalKind.UNSUSPEND_USER -> "Unsuspend an account"
        ProposalKind.REASSIGN_LICENCE -> "Re-assign a ${skuName?.let { "$it licence" } ?: "licence"}"
        ProposalKind.REVIEW -> "Review in the Admin console"
    }
}

package com.licencereclaim.agent

import com.licencereclaim.money.Currency
import com.licencereclaim.savings.PlanType
import java.time.LocalDate
import java.util.UUID

/** Briefing facts for the template, email and validator tests. */
object BriefingFixtures {
    val renewal: LocalDate = LocalDate.of(2027, 3, 1)
    val proposalId: UUID = UUID.fromString("00000000-0000-0000-0000-000000000042")

    private val noChanges = BriefingChanges(BriefingAmount.NONE, 0, BriefingAmount.NONE, 0, 0, 0, 0)
    private val noWatch = BriefingWatch(BriefingAmount.NONE, 0, 0, 0, null)

    /** 60 seats at 916.90 a month, nothing else to say. */
    fun priced(plan: PlanType = PlanType.ANNUAL_COMMITMENT, renewalDate: LocalDate? = renewal, currency: Currency = Currency.EUR) = BriefingFacts(
        primaryDomain = "example.test", currency = currency, planType = plan, renewalDate = renewalDate,
        scanOn = LocalDate.of(2026, 10, 21), previousScanOn = LocalDate.of(2026, 10, 14), thresholdDays = 90,
        idle = BriefingAmount(60, 91690, 0, true), idleIgnored = 0,
        realisableNowMinor = if (plan == PlanType.ANNUAL_COMMITMENT) null else 91690,
        realisableAtRenewalMinor = if (plan == PlanType.FLEXIBLE) null else 91690,
        figureEstimated = true, changes = noChanges, proposals = emptyList(), openProposalCount = 0, watch = noWatch, sample = false,
    )

    fun empty() = priced().copy(idle = BriefingAmount.NONE, realisableNowMinor = null, realisableAtRenewalMinor = null, figureEstimated = false)

    /** Seats nobody could price: the lead must say how many. */
    fun unpricedOnly() = priced().copy(idle = BriefingAmount(3, null, 3, false), figureEstimated = false)

    fun withIgnored(n: Int) = priced().copy(idleIgnored = n)

    fun proposal(monthlyMinor: Long? = 1380, realisable: Realisable = Realisable.AT_RENEWAL) = BriefingProposal(
        proposalId, ProposalKind.RELEASE_LICENCE, "Business Standard", monthlyMinor, realisable, 94,
        BriefingFactsBuilder.describe(ProposalKind.RELEASE_LICENCE, "Business Standard", 94),
    )

    fun changesOnly() = empty().copy(changes = everything().changes)
    fun watchOnly() = empty().copy(watch = everything().watch)
    fun proposeOnly() = empty().copy(proposals = listOf(proposal()), openProposalCount = 1)

    /** The five biggest of [open] open proposals, as the builder lists them. */
    fun manyProposals(open: Int = 113) = empty().copy(
        proposals = (1..BriefingFactsBuilder.MAX_PROPOSALS).map { proposal().copy(id = UUID.randomUUID()) },
        openProposalCount = open,
    )
    fun domain(d: String) = priced().copy(primaryDomain = d)

    /** Every part present, with unpriced seats, an ignored one, and a renewal ahead. */
    fun everything(plan: PlanType = PlanType.ANNUAL_COMMITMENT, renewalDate: LocalDate? = renewal) = priced(plan, renewalDate).copy(
        idle = BriefingAmount(60, 91690, 2, true), idleIgnored = 1,
        changes = BriefingChanges(BriefingAmount(2, 2760, 0, true), 1, BriefingAmount(1, 1500, 0, false), 1, 1, 1, 2),
        proposals = listOf(proposal(), proposal(null, Realisable.UNKNOWN_PLAN).copy(id = UUID.randomUUID())),
        openProposalCount = 2,
        watch = BriefingWatch(BriefingAmount(4, 5520, 0, true), 1, 3, 2, 40),
    )
}

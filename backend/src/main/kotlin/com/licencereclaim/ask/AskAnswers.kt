package com.licencereclaim.ask

import com.licencereclaim.agent.AddOnRelease
import com.licencereclaim.agent.Finding
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.Proposal
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalRules
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import java.util.UUID

/** What every answer shares: its figures, its cap, its approve-all step. Pure. */
object AskAnswers {
    const val MAX_ITEMS = 5
    /** `AgentController.MAX_BULK`: the most ids one approve-all takes. */
    const val MAX_APPROVE = 200
    /** With actions off, "See the {n} releases" scrolls Home's proposals into view. */
    const val PROPOSALS_ANCHOR = "/home#agent-proposals-heading"

    /** One line a sum may take: its amount, the currency it is in, where its price came from. */
    data class Priced(val minor: Long?, val currency: Currency?, val provenance: PriceProvenance?)

    fun provenanceOf(p: PriceProvenance?): AskProvenance? = when (p) {
        PriceProvenance.ADMIN_DECLARED -> AskProvenance.ADMIN_DECLARED
        PriceProvenance.LIST_PRICE_ESTIMATE -> AskProvenance.LIST_PRICE_ESTIMATE
        PriceProvenance.UNPRICED, null -> null
    }

    /** Spec §1.1: only lines priced in [currency] are summed, each under its provenance; nothing is converted or guessed. */
    fun parts(lines: Iterable<Priced>, currency: Currency): Map<AskProvenance, Long> =
        lines.mapNotNull { l ->
            val p = provenanceOf(l.provenance)
            if (l.minor != null && l.currency == currency && p != null) p to l.minor else null
        }.groupBy({ it.first }, { it.second }).mapValues { (_, ms) -> ms.sum() }

    fun count(n: Int, one: String, many: String, source: String, provenance: AskProvenance = AskProvenance.MEASURED): AskFigure {
        val label = AskText.label(provenance, emptySet())
        return AskFigure(n.toLong(), AskUnit.COUNT, null, provenance, emptyMap(), source, label, "$n ${AskText.pl(n, one, many)} · $label · $source")
    }

    /** A monthly sum; null when nothing is priced (never a zero). Any list-price part makes it an estimate (the conservative label). */
    fun money(parts: Map<AskProvenance, Long>, currency: Currency, source: String): AskFigure? {
        if (parts.isEmpty()) return null
        val total = parts.values.sum()
        val provenance = if (AskProvenance.LIST_PRICE_ESTIMATE in parts) AskProvenance.LIST_PRICE_ESTIMATE else AskProvenance.ADMIN_DECLARED
        val label = AskText.label(provenance, parts.keys)
        return AskFigure(total, AskUnit.MONEY_MONTHLY, currency, provenance, parts, source, label, "${AskText.perMonth(total, currency)} · $label · $source")
    }

    /** Ruling 308: only releases in the tenant's currency go behind an approve step, as Home sums them (spec §2.3). */
    fun inCurrency(releases: List<Proposal>, s: AskScan): List<Proposal> = releases.filter { it.currency == s.currency }

    /**
     * Spec §2.3: "Review the {n} releases" opens the existing Approve all dialog over exactly these ids (at most 200); with actions
     * off it is "See the {n} releases" and scrolls to the proposals. Only open releases count; null when there is none.
     * [AskStep.proposalIds] holds one id past [MAX_APPROVE] when there are more, so the client can tell "more than 200" and
     * approve the first 200 under "Review the first 200 releases"; the client sends at most [MAX_APPROVE] (ruling 305).
     */
    fun approveStep(releases: List<Proposal>, s: AskScan, addOn: Boolean = false): AskStep? {
        val ids = releases.filter { it.kind == ProposalKind.RELEASE_LICENCE && it.state == ProposalState.PROPOSED }.map { it.id }.distinct()
        if (ids.isEmpty()) return null
        val sent = ids.take(MAX_APPROVE + 1)
        return if (s.actionsEnabled) AskStep(AskStepKind.APPROVE_ALL, AskText.reviewReleases(ids.size, addOn), proposalIds = sent)
        else AskStep(AskStepKind.HOME, AskText.seeReleases(ids.size), href = PROPOSALS_ANCHOR, proposalIds = sent)
    }

    /** Builds an answer, capping [items] at [MAX_ITEMS] and counting the rest. */
    fun answer(
        question: AskQuestion, state: AskState, sentence: String, notes: List<String> = emptyList(), figures: List<AskFigure> = emptyList(),
        items: List<AskItem> = emptyList(), listHref: String? = null, listLabel: String? = null, next: List<AskStep?> = emptyList(),
        itemsHeading: String? = null,
    ): AskAnswer = AskAnswer(
        question, state, sentence, notes, figures, items.take(MAX_ITEMS), (items.size - MAX_ITEMS).coerceAtLeast(0),
        listHref, listLabel, itemsHeading.takeIf { items.isNotEmpty() }, next.filterNotNull(),
    )

    fun unjudgeable(q: AskQuestion, s: AskScan): AskAnswer = answer(q, AskState.UNKNOWN, AskText.unjudgeable(s.agent))
}

/**
 * The open proposals an answer may link: Home's own list ([com.licencereclaim.persistence.ProposalRepository.open], ruling 280),
 * told apart by the findings they rest on, by [AddOnRelease.ids] itself (ruling 197, ruling 306): one rule, one place.
 */
class OpenProposals(proposals: List<Proposal>, findings: List<Finding>) {
    private val kindOf: Map<UUID, FindingKind> = findings.associate { it.id to it.kind }
    private val open = proposals.filter { it.state == ProposalState.PROPOSED }
    private val addOnIds: Set<UUID> = AddOnRelease.ids(open, findings)

    private fun restsOn(p: Proposal, kinds: Set<FindingKind>) = p.findingIds.any { kindOf[it] in kinds }

    /** Workspace releases resting on an idle finding: the open releases that are not add-on releases. */
    fun idleReleases(): List<Proposal> =
        open.filter { it.kind == ProposalKind.RELEASE_LICENCE && it.id !in addOnIds && restsOn(it, FindingKind.IDLE_KINDS) }

    fun idleRelease(seat: UUID): Proposal? = idleReleases().firstOrNull { it.subjectId == seat }

    fun addOnReleases(): List<Proposal> = open.filter { it.id in addOnIds }

    fun addOnRelease(seat: UUID, sku: String): Proposal? = addOnReleases().firstOrNull { it.subjectId == seat && it.skuId == sku }

    /** A review resting on a [kind] finding about [seat] (null: the domain), of [sku] when given. */
    fun review(seat: UUID?, kind: FindingKind, sku: String? = null): Proposal? = open.firstOrNull {
        it.kind == ProposalKind.REVIEW && it.subjectId == seat && (sku == null || it.skuId == sku) && restsOn(it, setOf(kind))
    }

    fun archivedUserReview(seat: UUID): Proposal? = open.firstOrNull { it.key == ProposalRules.archiveReviewKey(seat) }
}

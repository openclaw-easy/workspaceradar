package com.licencereclaim.insight

import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.savings.PlanType

/** Pure. Builds and ranks the brief's actions (AI insights spec §2.4). Code decides; AI only words it. */
object BriefFactsBuilder {
    const val MAX_ACTIONS = 5

    /** Seat-list filters a brief action links to. Each one lists exactly the seats the action
     *  counts (Rule 9), so its row count equals the action's COUNT figure; `BriefApiTest` checks
     *  that on a real scan. The frontend's `SeatsFilterValue` carries the same strings. */
    const val SEATS_DORMANT_SUSPENDED = "DORMANT_SUSPENDED"
    const val SEATS_DORMANT_ENABLED = "DORMANT_ENABLED"
    const val SEATS_AT_RISK_BEFORE_RENEWAL = "AT_RISK_BEFORE_RENEWAL"
    private val TRAILING = listOf(BriefActionKind.DECLARE_PLAN, BriefActionKind.PRICE_MISSING, BriefActionKind.SCAN_INCOMPLETE)

    fun build(inputs: BriefInputs): BriefFacts {
        val c = inputs.currency
        val dormant = inputs.seatSavings.filter { it.verdict.state == DormancyState.DORMANT }
        // A suspended seat whose licence was already removed has nothing to release: the verdict
        // is licence-blind, the action is not (2026-10-25 audit). The seat-list filter behind
        // SEATS_DORMANT_SUSPENDED applies the same licence condition.
        val suspendedStillLicensed = dormant.filter { it.verdict.suspended && it.licences.isNotEmpty() }
        val candidates = listOfNotNull(
            moneyAction(BriefActionKind.SUSPENDED_STILL_LICENSED, suspendedStillLicensed.map { it.licences }, c, false, BriefLink("seats", SEATS_DORMANT_SUSPENDED)),
            moneyAction(BriefActionKind.DORMANT_ENABLED, dormant.filter { !it.verdict.suspended }.map { it.licences }, c, false, BriefLink("seats", SEATS_DORMANT_ENABLED)),
            aiAction(inputs, c),
            moneyAction(BriefActionKind.NEVER_USED_LICENCES, inputs.neverUsed, c, false, BriefLink("seats", "NEVER_USED")),
            moneyAction(BriefActionKind.AT_RISK_BEFORE_RENEWAL, inputs.atRiskBeforeRenewal, c, true, BriefLink("seats", SEATS_AT_RISK_BEFORE_RENEWAL)),
            countAction(BriefActionKind.ADMINS_WITHOUT_2SV, inputs.adminsWithout2sv, BriefLink("security")),
            if (inputs.planType == PlanType.UNKNOWN) Candidate(BriefActionKind.DECLARE_PLAN, emptyList(), BriefLink("settings"), 0) else null,
            countAction(BriefActionKind.PRICE_MISSING, inputs.unpricedSeatCount, BriefLink("settings")),
            if (inputs.scanPartial) Candidate(BriefActionKind.SCAN_INCOMPLETE, emptyList(), null, 0) else null,
        )
        val ranked = candidates.sortedWith(
            compareBy<Candidate> { rankBand(it.kind) }
                .thenByDescending { it.moneyMinor }
                .thenBy { it.kind.ordinal },
        ).take(MAX_ACTIONS)
        return BriefFacts(
            currency = c,
            planType = inputs.planType,
            renewalDate = inputs.renewalDate,
            realisableAtRenewalOnly = inputs.planType != PlanType.FLEXIBLE,
            actions = ranked.mapIndexed { i, cand -> BriefAction("a${i + 1}", cand.kind, cand.figures, cand.link, cand.unpricedSeats) },
        )
    }

    private data class Candidate(
        val kind: BriefActionKind, val figures: List<BriefFigure>, val link: BriefLink?, val moneyMinor: Long, val unpricedSeats: Int = 0,
    )

    /** 0 = security first, 1 = money, 2 = missing inputs and incomplete scan last. */
    private fun rankBand(kind: BriefActionKind) = when (kind) {
        BriefActionKind.ADMINS_WITHOUT_2SV -> 0
        in TRAILING -> 2
        else -> 1
    }

    private fun count(n: Int, provenance: FigureProvenance) = BriefFigure(n.toLong(), FigureUnit.COUNT, null, provenance, n.toString())

    private fun countAction(kind: BriefActionKind, n: Int, link: BriefLink) =
        if (n <= 0) null else Candidate(kind, listOf(count(n, FigureProvenance.MEASURED)), link, 0)

    private fun moneyAction(kind: BriefActionKind, seats: List<List<PricedLicence>>, c: Currency, projection: Boolean, link: BriefLink): Candidate? {
        if (seats.isEmpty()) return null
        val priced = seats.flatten().filter { it.monthlyAmount != null }
        val countProv = if (projection) FigureProvenance.PROJECTION else FigureProvenance.MEASURED
        val figures = mutableListOf(count(seats.size, countProv))
        var minor = 0L
        if (priced.isNotEmpty()) {
            val total = priced.fold(Money.zero(c)) { acc, l -> acc + l.monthlyAmount!! }
            minor = total.minorUnits
            val prov = when {
                projection -> FigureProvenance.PROJECTION
                priced.any { it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE } -> FigureProvenance.LIST_PRICE_ESTIMATE
                else -> FigureProvenance.ADMIN_DECLARED
            }
            figures += BriefFigure(total.minorUnits, FigureUnit.MONEY_MONTHLY, c, prov, total.format())
        }
        // The count is every seat (it must equal the linked list); the money only the priced lines.
        // A seat with any unpriced licence is only partly in the total, as in SavingsEngine.
        val unpriced = seats.count { s -> s.any { it.monthlyAmount == null } }
        return Candidate(kind, figures, link, minor, unpriced)
    }

    private fun aiAction(inputs: BriefInputs, c: Currency): Candidate? {
        val unused = inputs.aiSeats.filter { it.verdict == AiSeatVerdict.NO_ACTIVITY_IN_APPS }
        if (unused.isEmpty()) return null
        val lines = unused.map { r ->
            listOf(PricedLicence(r.seatId, r.skuId, r.monthlyAmountMinor?.let { Money(it, r.currency) }, r.provenance))
        }
        return moneyAction(BriefActionKind.UNUSED_AI_ADDONS, lines, c, false, BriefLink("ai"))
    }
}

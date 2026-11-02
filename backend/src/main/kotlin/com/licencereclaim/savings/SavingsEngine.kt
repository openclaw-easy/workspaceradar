package com.licencereclaim.savings

import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import java.time.LocalDate

/** Pure. Joins dormancy verdicts to priced licences and qualifies the result by plan type. */
class SavingsEngine {

    fun summarise(
        seats: List<SeatSavings>,
        planType: PlanType,
        renewalDate: LocalDate?,
        currency: Currency,
    ): SavingsSummary {
        val dormant = seats.filter { it.verdict.state == DormancyState.DORMANT }

        val priced = dormant.flatMap { it.licences }.filter { it.monthlyAmount != null }
        val total = priced.fold(Money.zero(currency)) { acc, licence -> acc + licence.monthlyAmount!! }

        val byProvenance = priced
            .groupBy { it.provenance }
            .mapValues { (_, group) -> group.fold(Money.zero(currency)) { acc, l -> acc + l.monthlyAmount!! } }

        // A seat with no licences at all costs nothing and is not "unpriced" -- there was
        // nothing to price. Any seat holding a licence we could not price counts, including one
        // whose other licence did price: its cost is only partly in the total, and leaving it
        // out would present an incomplete total as complete.
        val unpriced = dormant.count { seat -> seat.licences.any { it.provenance == PriceProvenance.UNPRICED } }

        // Item 5 of the batch-2 fix wave: on a fresh deploy with no sku_price rows seeded
        // (Rule 3 forbids seeding a guessed rate -- see CLAUDE.md and RetentionScheduler's
        // sibling caveat), every SKU resolves to UNPRICED and `total` above folds to
        // Money.zero -- indistinguishable, on the wire, from "we checked and there is
        // genuinely nothing to save". Those are not the same claim: one is "no dormant seats",
        // the other is "we could not price any of the dormant seats we found" -- and only the
        // first one is safe to show as `{minorUnits: 0}`. `null` is structurally distinct from
        // a real zero, the same way SavingsSummary already has no unqualified total field (see
        // that class's own KDoc) -- this is that same principle applied to the "we have no
        // price data at all" case specifically.
        //
        // Fix-wave minor finding: `priced.isEmpty()` alone also fires when every dormant seat
        // simply holds no licences at all -- that is the exact case [unpriced] above (one
        // paragraph up) deliberately does NOT count as unpriced, "there was nothing to price".
        // A domain of licence-less dormant seats is correctly a real zero, not "we could not
        // price anything" -- so the two rules must agree: `nothingPriced` requires at least one
        // dormant seat to actually hold a licence (`dormant.any { it.licences.isNotEmpty() }`)
        // as well as nothing having priced. A domain with no dormant seats at all keeps
        // reporting Money.zero too, for the same underlying reason (see `an empty domain
        // produces zero, not an error` in SavingsEngineTest).
        val nothingPriced = dormant.any { it.licences.isNotEmpty() } && priced.isEmpty()

        return SavingsSummary(
            currency = currency,
            realisableNow = if (nothingPriced || planType == PlanType.ANNUAL_COMMITMENT) null else total,
            realisableAtRenewal = if (nothingPriced || planType == PlanType.FLEXIBLE) null else total,
            renewalDate = renewalDate,
            planType = planType,
            dormantSeatCount = dormant.size,
            unpricedDormantSeatCount = unpriced,
            suspendedDormantSeatCount = dormant.count { it.verdict.suspended },
            unknownSeatCount = seats.count { it.verdict.state == DormancyState.UNKNOWN },
            activeSeatCount = seats.count { it.verdict.state == DormancyState.ACTIVE },
            byProvenance = byProvenance,
            licensedDormantSeatCount = dormant.count { it.licences.isNotEmpty() },
            licensedSuspendedSeatCount = dormant.count { it.verdict.suspended && it.licences.isNotEmpty() },
        )
    }
}

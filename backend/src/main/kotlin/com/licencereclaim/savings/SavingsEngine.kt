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
        // nothing to price. Only a seat whose every licence failed to resolve counts here.
        val unpriced = dormant.count { seat ->
            seat.licences.isNotEmpty() && seat.licences.all { it.provenance == PriceProvenance.UNPRICED }
        }

        return SavingsSummary(
            currency = currency,
            realisableNow = if (planType != PlanType.ANNUAL_COMMITMENT) total else null,
            realisableAtRenewal = if (planType != PlanType.FLEXIBLE) total else null,
            renewalDate = renewalDate,
            planType = planType,
            dormantSeatCount = dormant.size,
            unpricedDormantSeatCount = unpriced,
            suspendedDormantSeatCount = dormant.count { it.verdict.suspended },
            unknownSeatCount = seats.count { it.verdict.state == DormancyState.UNKNOWN },
            activeSeatCount = seats.count { it.verdict.state == DormancyState.ACTIVE },
            byProvenance = byProvenance,
        )
    }
}

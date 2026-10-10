package com.licencereclaim.renewal

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsEngine
import com.licencereclaim.savings.SeatSavings
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Why there is, or is not, a renewal plan. Only [READY] carries seats. Every other state is a
 * sentence the UI says instead -- a plan is never shown for a tenant whose contract it does not
 * fit (docs/FEATURES.md, Batch 4 feature 3).
 */
enum class RenewalPlanState {
    /** The declared plan is not an annual commitment: savings are realisable now, not at renewal. */
    NOT_ANNUAL,

    /** Annual, but no renewal date declared. The UI asks for one. */
    NEEDS_RENEWAL_DATE,

    /** The declared renewal date is in the past. The UI asks for the next one. */
    RENEWAL_PASSED,
    READY,
}

data class RenewalSeat(
    val seatId: UUID,
    val skuIds: List<String>,
    /** Sum of this seat's priced licences; null when none is priced. */
    val monthlyAtRenewal: Money?,
    /** Set only when every priced licence on the seat shares one provenance. */
    val provenance: PriceProvenance?,
    val unpricedLicenceCount: Int,
    val confidence: Confidence,
    val daysInactive: Int?,
    val suspended: Boolean,
)

data class RenewalPlan(
    val state: RenewalPlanState,
    val renewalDate: LocalDate?,
    val daysToRenewal: Long?,
    /** Exactly the savings envelope's `realisableAtRenewal`: taken from [SavingsEngine], never
     *  re-added here, so the plan cannot show a figure the dashboard does not. */
    val atRenewalTotal: Money?,
    val seats: List<RenewalSeat>,
    /** At least one price is Google's list price. An annual tenant is priced at Google's
     *  annual-commitment rates, so on this (annual-only) plan the estimate matches the plan the
     *  admin declared; it is still an estimate, not their invoice, and the UI says so. */
    val listPriceOnAnnualPlan: Boolean,
)

/** Pure. Orders a scan's dormant seats by what releasing them saves at renewal. */
class RenewalPlanner(private val savings: SavingsEngine) {

    fun plan(
        seats: List<SeatSavings>,
        planType: PlanType,
        renewalDate: LocalDate?,
        currency: Currency,
        today: LocalDate,
    ): RenewalPlan {
        fun empty(state: RenewalPlanState) = RenewalPlan(state, renewalDate, null, null, emptyList(), false)
        if (planType != PlanType.ANNUAL_COMMITMENT) return empty(RenewalPlanState.NOT_ANNUAL)
        if (renewalDate == null) return empty(RenewalPlanState.NEEDS_RENEWAL_DATE)
        if (renewalDate.isBefore(today)) return empty(RenewalPlanState.RENEWAL_PASSED)

        val candidates = seats
            // A dormant seat holding no licence has nothing to release.
            .filter { it.verdict.state == DormancyState.DORMANT && it.licences.isNotEmpty() }
            .map { seat ->
                val priced = seat.licences.filter { it.monthlyAmount != null }
                RenewalSeat(
                    seatId = seat.verdict.seatId,
                    skuIds = seat.licences.map { it.skuId }.sorted(),
                    monthlyAtRenewal = priced.takeIf { it.isNotEmpty() }
                        ?.fold(Money.zero(currency)) { acc, l -> acc + l.monthlyAmount!! },
                    provenance = priced.map { it.provenance }.distinct().singleOrNull(),
                    unpricedLicenceCount = seat.licences.size - priced.size,
                    confidence = seat.verdict.confidence,
                    daysInactive = seat.verdict.daysInactive,
                    suspended = seat.verdict.suspended,
                )
            }
            .sortedWith(
                // Biggest saving first; a confident verdict before a degraded one at the same
                // price; unpriced seats last, since there is no number to rank them by.
                compareByDescending<RenewalSeat> { it.monthlyAtRenewal?.minorUnits ?: -1L }
                    .thenBy { if (it.confidence == Confidence.HIGH) 0 else 1 }
                    .thenBy { it.seatId },
            )

        return RenewalPlan(
            state = RenewalPlanState.READY,
            renewalDate = renewalDate,
            daysToRenewal = ChronoUnit.DAYS.between(today, renewalDate),
            atRenewalTotal = savings.summarise(seats, planType, renewalDate, currency).realisableAtRenewal,
            seats = candidates,
            listPriceOnAnnualPlan = seats.any { s ->
                s.verdict.state == DormancyState.DORMANT &&
                    s.licences.any { it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE }
            },
        )
    }
}

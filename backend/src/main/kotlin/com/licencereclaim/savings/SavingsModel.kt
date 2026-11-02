package com.licencereclaim.savings

import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import java.time.LocalDate

/** Declared by the admin -- no Google API exposes it (spec section 2.3). */
enum class PlanType { FLEXIBLE, ANNUAL_COMMITMENT, UNKNOWN }

data class SeatSavings(val verdict: DormancyVerdict, val licences: List<PricedLicence>)

/**
 * The figure the admin sees.
 *
 * There is deliberately no unqualified total field: on an annual commitment plan the
 * saving cannot be taken this month, and a bare number would promise something the
 * customer's contract cannot deliver. Realisability is part of the figure.
 */
data class SavingsSummary(
    val currency: Currency,
    val realisableNow: Money?,
    val realisableAtRenewal: Money?,
    val renewalDate: LocalDate?,
    val planType: PlanType,
    val dormantSeatCount: Int,
    val unpricedDormantSeatCount: Int,
    val suspendedDormantSeatCount: Int,
    val unknownSeatCount: Int,
    val activeSeatCount: Int,
    val byProvenance: Map<PriceProvenance, Money>,
    /** Of [dormantSeatCount], those holding a licence: a dormant seat with none is real, and costs nothing. */
    val licensedDormantSeatCount: Int = dormantSeatCount,
    /** Of [suspendedDormantSeatCount], those holding a licence. */
    val licensedSuspendedSeatCount: Int = suspendedDormantSeatCount,
)

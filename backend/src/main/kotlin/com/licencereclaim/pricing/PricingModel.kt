package com.licencereclaim.pricing

import com.licencereclaim.money.Money
import java.time.LocalDate
import java.util.UUID

/** Where a figure's price came from. Shown to the admin beside every amount. */
enum class PriceProvenance { ADMIN_DECLARED, LIST_PRICE_ESTIMATE, UNPRICED }

/**
 * Which of Google's two published plans a list price is for. Flexible (monthly, no commitment)
 * costs more per seat than the annual commitment, so the two are separate rows, never one scaled
 * from the other (pricing CSV header).
 */
enum class ListPricePlan { ANNUAL, FLEXIBLE }

/**
 * A maintained list price. No Google API supplies this -- see spec section 2.1. [source] names
 * the page, the plan and the capture date; [plan] is the same fact as data, so a reader can pick
 * the rows for a tenant's plan without parsing [source].
 */
data class SkuPrice(
    val skuId: String,
    val monthlyPrice: Money,
    val source: String,
    val effectiveFrom: LocalDate,
    val plan: ListPricePlan = ListPricePlan.ANNUAL,
)

/** A rate the admin told us they actually pay. */
data class PriceOverride(val skuId: String, val monthlyPrice: Money)

data class PricedLicence(
    val seatId: UUID,
    val skuId: String,
    val monthlyAmount: Money?,
    val provenance: PriceProvenance,
) {
    init {
        require((monthlyAmount == null) == (provenance == PriceProvenance.UNPRICED)) {
            "an amount must be present exactly when the licence is priced"
        }
    }
}

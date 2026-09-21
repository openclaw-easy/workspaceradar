package com.licencereclaim.pricing

import com.licencereclaim.money.Currency
import java.time.LocalDate
import java.util.UUID

/**
 * Pure. Resolution order is admin override, then maintained list price, then UNPRICED.
 *
 * A price in a currency other than the tenant's is never converted -- we do not hold
 * exchange rates and an invented rate would make the figure untraceable.
 */
class PricingEngine {

    fun price(
        seatId: UUID,
        skuId: String,
        tenantCurrency: Currency,
        overrides: Map<String, PriceOverride>,
        listPrices: List<SkuPrice>,
        asOf: LocalDate,
    ): PricedLicence {
        overrides[skuId]
            ?.takeIf { it.monthlyPrice.currency == tenantCurrency }
            ?.let { return PricedLicence(seatId, skuId, it.monthlyPrice, PriceProvenance.ADMIN_DECLARED) }

        listPrices
            .filter { it.skuId == skuId }
            .filter { it.monthlyPrice.currency == tenantCurrency }
            .filter { !it.effectiveFrom.isAfter(asOf) }
            .maxByOrNull { it.effectiveFrom }
            ?.let { return PricedLicence(seatId, skuId, it.monthlyPrice, PriceProvenance.LIST_PRICE_ESTIMATE) }

        return PricedLicence(seatId, skuId, null, PriceProvenance.UNPRICED)
    }
}

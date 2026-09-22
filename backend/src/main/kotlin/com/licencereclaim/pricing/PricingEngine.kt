package com.licencereclaim.pricing

import com.licencereclaim.money.Currency
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.UUID

/**
 * Pure. Resolution order is admin override, then maintained list price, then UNPRICED.
 *
 * A price in a currency other than the tenant's is never converted -- we do not hold
 * exchange rates and an invented rate would make the figure untraceable.
 *
 * `@Component` so [com.licencereclaim.scan.RosterStage] (and any future stage) can have it
 * autowired -- it was previously constructed by hand at every call site (it is stateless, so
 * that was harmless), but a Spring-managed `@Component` that declares it as a constructor
 * dependency needs Spring to be able to supply one.
 */
@Component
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

        // Selects the most recent effective price. Ties on (skuId, currency, effectiveFrom)
        // break on `source` so the result is deterministic and never depends on the order
        // rows arrive in -- Batch 2 supplies these from a SQL query with no ORDER BY, and an
        // input-order-dependent tie-break would make the headline figure non-reproducible.
        listPrices
            .filter { it.skuId == skuId }
            .filter { it.monthlyPrice.currency == tenantCurrency }
            .filter { !it.effectiveFrom.isAfter(asOf) }
            .maxWithOrNull(compareBy({ it.effectiveFrom }, { it.source }))
            ?.let { return PricedLicence(seatId, skuId, it.monthlyPrice, PriceProvenance.LIST_PRICE_ESTIMATE) }

        return PricedLicence(seatId, skuId, null, PriceProvenance.UNPRICED)
    }
}

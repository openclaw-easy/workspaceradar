package com.licencereclaim.insight

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.pricing.PricingEngine
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Prices the licences of seats that have no `savings_line` (ACTIVE seats: at-risk and
 * never-used), through the same [PricingEngine], overrides and list prices as everything else.
 * So a figure here can never disagree with the dashboard's rules (Rule 3).
 */
@Component
class InsightPricing(
    private val results: ScanResultRepository,
    private val prices: SkuPriceRepository,
    private val engine: PricingEngine,
    private val calendar: BusinessCalendar,
) {
    /** One (seat, SKU) pair each, through the same engine, whether or not any scan still lists it. */
    fun priced(tenant: Tenant, seatSkus: Collection<Pair<UUID, String>>): Map<Pair<UUID, String>, PricedLicence> {
        if (seatSkus.isEmpty()) return emptyMap()
        val asOf = calendar.today()
        val overrides = prices.overrides(tenant.id)
        val listPrices = prices.listPrices(tenant.currency, tenant.planType, asOf)
        return seatSkus.distinct().associateWith { (seat, sku) -> engine.price(seat, sku, tenant.currency, overrides, listPrices, asOf) }
    }

    fun licences(tenant: Tenant, jobId: UUID, seatIds: Set<UUID>): Map<UUID, List<PricedLicence>> {
        if (seatIds.isEmpty()) return emptyMap()
        val asOf = calendar.today()
        val overrides = prices.overrides(tenant.id)
        val listPrices = prices.listPrices(tenant.currency, tenant.planType, asOf)
        return results.seatLicenceSkus(tenant.id, jobId)
            .filterKeys { it in seatIds }
            .mapValues { (seatId, skus) -> skus.map { engine.price(seatId, it, tenant.currency, overrides, listPrices, asOf) } }
    }
}

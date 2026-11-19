package com.licencereclaim.scan

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.SkuSeats
import com.licencereclaim.savings.UnassignedSeats
import com.licencereclaim.savings.UnassignedSeatsCalculator
import org.springframework.stereotype.Service

/** One SKU the domain holds, with every price fact about it and the seats the admin pays for. */
data class DomainLicence(
    val skuId: String,
    val skuName: String,
    /** Seats holding it in the latest scan that recorded licences (MEASURED). */
    val assigned: Int,
    val listPrice: Money?,
    val declaredPrice: Money?,
    /** Seats the admin says they pay for (ADMIN_DECLARED); null when not declared. */
    val committedSeats: Int?,
    /** Held only as an add-on: priceable, but no seat count is taken and no unassigned figure made (ruling 184, amended). */
    val addOn: Boolean = false,
    /** Ruling 228: an Archived User SKU offered for the admin's own price only, listed under its own heading. */
    val archivedUserOption: Boolean = false,
)

/**
 * The domain's licences as Settings lists them, and the paid-but-unassigned figure built from
 * the same rows, so the two can never disagree about a SKU's price or seat count.
 */
@Service
class DomainLicenceService(
    private val prices: SkuPriceRepository,
    private val calendar: BusinessCalendar,
    private val calculator: UnassignedSeatsCalculator,
) {

    fun licences(tenant: Tenant): List<DomainLicence> {
        // The same resolution as PricingEngine: the most recent effective price, ties by source.
        val list = prices.listPrices(tenant.currency, tenant.planType, calendar.today())
            .groupBy { it.skuId }
            .mapValues { (_, ps) -> ps.maxWith(compareBy({ it.effectiveFrom }, { it.source })).monthlyPrice }
        val declared = prices.overrides(tenant.id).mapValues { it.value.monthlyPrice }
            .filterValues { it.currency == tenant.currency }
        val committed = prices.commitments(tenant.id)
        val held = prices.domainSkus(tenant.id)
        // A seat count declared for a SKU no seat holds any more still counts: every seat is unassigned.
        val notHeld = committed.keys - held.map { it.skuId }.toSet()
        val names = prices.skuNamesSeen(tenant.id)
        val addOns = prices.addOnOnlySkus(tenant.id)
        val listed = held.map { it.skuId }.toSet() + notHeld
        // Ruling 228: the one rule in SkuPriceRepository. Price only and only the admin's (Rule 3): never a list price.
        val options = prices.archivedUserOptions(tenant.id).filter { it !in listed }.sorted()
        return held.map { DomainLicence(it.skuId, it.skuName, it.seatCount, list[it.skuId], declared[it.skuId], committed[it.skuId], it.skuId in addOns) } +
            notHeld.sorted().map { DomainLicence(it, names[it] ?: it, 0, list[it], declared[it], committed[it], it in addOns) } +
            options.map { DomainLicence(it, AddOnProducts.ARCHIVED_USER_SKU_NAMES[it] ?: it, 0, null, declared[it], null, addOn = true, archivedUserOption = true) }
    }

    /** Every SKU's price for this tenant: the declared rate, else the list price, else unpriced. */
    fun skuPrices(tenant: Tenant): (String) -> Pair<Long?, PriceProvenance> {
        val list = prices.listPrices(tenant.currency, tenant.planType, calendar.today())
            .groupBy { it.skuId }
            .mapValues { (_, ps) -> ps.maxWith(compareBy({ it.effectiveFrom }, { it.source })).monthlyPrice.minorUnits }
        val declared = prices.overrides(tenant.id).filterValues { it.monthlyPrice.currency == tenant.currency }
            .mapValues { it.value.monthlyPrice.minorUnits }
        return { sku ->
            declared[sku]?.let { it to PriceProvenance.ADMIN_DECLARED }
                ?: list[sku]?.let { it to PriceProvenance.LIST_PRICE_ESTIMATE }
                ?: (null to PriceProvenance.UNPRICED)
        }
    }

    /**
     * Add-on SKUs are left out (final review I2): their "assigned" comes from an optional, per-product read, so a product
     * unread on the newest add-on scan would read as every paid seat unassigned, a figure from a read that did not happen.
     */
    fun unassigned(tenant: Tenant): UnassignedSeats = calculator.calculate(
        licences(tenant).filterNot { it.addOn }.map { l ->
            val price = l.declaredPrice ?: l.listPrice
            SkuSeats(
                skuId = l.skuId,
                skuName = l.skuName,
                assigned = l.assigned,
                committed = l.committedSeats,
                monthlyMinor = price?.minorUnits,
                provenance = when {
                    l.declaredPrice != null -> PriceProvenance.ADMIN_DECLARED
                    l.listPrice != null -> PriceProvenance.LIST_PRICE_ESTIMATE
                    else -> PriceProvenance.UNPRICED
                },
            )
        },
        tenant.planType,
    )
}

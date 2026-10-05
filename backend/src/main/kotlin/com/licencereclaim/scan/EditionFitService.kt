package com.licencereclaim.scan

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.persistence.EditionScanRecord
import com.licencereclaim.persistence.EditionScanRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.BusinessEdition
import com.licencereclaim.savings.EditionFit
import com.licencereclaim.savings.EditionFitEngine
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * The edition check (feature 15) for one scan: that scan's measured facts, joined at read time to
 * the domain's seats per edition and to the price of every Business edition (the admin's declared
 * rate, else the list price) -- so a price or plan changed later applies at once.
 */
@Service
class EditionFitService(
    private val facts: EditionScanRepository,
    private val licences: DomainLicenceService,
    private val prices: SkuPriceRepository,
    private val calendar: BusinessCalendar,
    private val engine: EditionFitEngine,
) {

    /** Null when the scan recorded no edition facts (it ran before the check existed, or is still running). */
    fun assess(tenant: Tenant, jobId: UUID): Pair<EditionScanRecord, EditionFit>? {
        val record = facts.find(tenant.id, jobId) ?: return null
        val seats = licences.licences(tenant)
            .mapNotNull { l -> BusinessEdition.ofSku(l.skuId)?.let { it to l.assigned } }
            .toMap()
        val list = prices.listPrices(tenant.currency, calendar.today())
            .groupBy { it.skuId }
            .mapValues { (_, ps) -> ps.maxWith(compareBy({ it.effectiveFrom }, { it.source })).monthlyPrice.minorUnits }
        val declared = prices.overrides(tenant.id).filterValues { it.monthlyPrice.currency == tenant.currency }
        val editionPrices = BusinessEdition.entries.associateWith { e ->
            declared[e.skuId]?.let { it.monthlyPrice.minorUnits to PriceProvenance.ADMIN_DECLARED }
                ?: list[e.skuId]?.let { it to PriceProvenance.LIST_PRICE_ESTIMATE }
                ?: (null to PriceProvenance.UNPRICED)
        }
        val usedMb = record.usedMb.takeIf { record.storageFetched }
        return record to engine.assess(seats, usedMb, record.vaultUsed, editionPrices, tenant.planType)
    }
}

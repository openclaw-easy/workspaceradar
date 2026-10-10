package com.licencereclaim.scan

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.persistence.EditionScanRecord
import com.licencereclaim.persistence.EditionScanRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.BusinessEdition
import com.licencereclaim.savings.EditionFit
import com.licencereclaim.savings.EditionFitEngine
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * The edition check (feature 15) for one scan: that scan's measured facts and that scan's seats
 * per edition, joined at read time to the price of every Business edition (the admin's declared
 * rate, else the list price) -- so a price or plan changed later applies at once. Seats the same
 * scan already counts in full -- dormant seats, shared mailboxes -- are passed on, so the edition
 * saving never counts them a second time.
 */
@Service
class EditionFitService(
    private val facts: EditionScanRepository,
    private val results: ScanResultRepository,
    private val mailboxes: SharedMailboxService,
    private val prices: SkuPriceRepository,
    private val calendar: BusinessCalendar,
    private val engine: EditionFitEngine,
) {

    /** Null when the scan recorded no edition facts (it ran before the check existed, or is still running). */
    fun assess(tenant: Tenant, jobId: UUID): Pair<EditionScanRecord, EditionFit>? {
        val record = facts.find(tenant.id, jobId) ?: return null
        // The seats of this scan, not of the latest one: its storage was measured against them.
        val skusBySeat = results.seatLicenceSkus(tenant.id, jobId)
        val seats = BusinessEdition.entries
            .associateWith { e -> skusBySeat.values.count { e.skuId in it } }
            .filterValues { it > 0 }
        val dormant = results.verdicts(tenant.id, jobId).filter { it.state == DormancyState.DORMANT }.map { it.seatId }
        val counted = (dormant + mailboxes.find(tenant, jobId).candidates.map { it.seatId }).toSet()
            .count { seat -> skusBySeat[seat].orEmpty().any { BusinessEdition.ofSku(it) != null } }
        val list = prices.listPrices(tenant.currency, tenant.planType, calendar.today())
            .groupBy { it.skuId }
            .mapValues { (_, ps) -> ps.maxWith(compareBy({ it.effectiveFrom }, { it.source })).monthlyPrice.minorUnits }
        val declared = prices.overrides(tenant.id).filterValues { it.monthlyPrice.currency == tenant.currency }
        val editionPrices = BusinessEdition.entries.associateWith { e ->
            declared[e.skuId]?.let { it.monthlyPrice.minorUnits to PriceProvenance.ADMIN_DECLARED }
                ?: list[e.skuId]?.let { it to PriceProvenance.LIST_PRICE_ESTIMATE }
                ?: (null to PriceProvenance.UNPRICED)
        }
        val editionListPrices = BusinessEdition.entries.mapNotNull { e -> list[e.skuId]?.let { e to it } }.toMap()
        val usedMb = record.usedMb.takeIf { record.storageFetched }
        return record to engine.assess(seats, usedMb, record.vaultUsed, editionPrices, editionListPrices, tenant.planType, counted)
    }
}

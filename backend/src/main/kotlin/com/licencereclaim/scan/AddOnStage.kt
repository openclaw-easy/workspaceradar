package com.licencereclaim.scan

import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.matchedToDirectory
import com.licencereclaim.persistence.AddOnLicenceRecord
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.AddOnScanRecord
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PricingEngine
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * Every other licence a seat holds (spec 2026-11-19 §3), read after the roster and isolated like [AiSeatStage]:
 * [ScanOrchestrator] calls it inside its own try/catch, so it can never fail a scan or move its savings figure. An
 * assignment naming no Directory user is left out and counted, as the roster's are. Priced through the same engine;
 * no list price is seeded, so a line is the admin's declared price or unpriced.
 */
@Component
class AddOnStage(
    private val pricing: PricingEngine,
    private val prices: SkuPriceRepository,
    private val repo: AddOnRepository,
) {
    private val log = LoggerFactory.getLogger(AddOnStage::class.java)

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, today: LocalDate, roster: Roster) {
        val listing = client.listAddOnAssignments()
        val match = listing.assignments.matchedToDirectory(roster.users)
        if (match.unmatched.isNotEmpty()) {
            log.warn("scan {} tenant {}: {} add-on assignment(s) name no Directory user; left out", job.id, tenant.id, match.unmatched.size)
        }
        val overrides = prices.overrides(tenant.id)
        val listPrices = prices.listPrices(tenant.currency, tenant.planType, today)
        val lines = match.matched.distinctBy { it.userId to it.skuId }.map { a ->
            val seatId = ReclamationCalculator.seatIdFor(tenant.id, a.userId)
            val priced = pricing.price(seatId, a.skuId, tenant.currency, overrides, listPrices, today)
            AddOnLicenceRecord(seatId, a.productId, a.skuId, a.skuName, priced.monthlyAmount?.minorUnits, tenant.currency, priced.provenance)
        }
        repo.save(tenant.id, job.id, AddOnScanRecord(true, listing.unreadProducts, listing.notReadableProducts, match.unmatched.size, null), lines)
    }

    /** The read could not run: every product unknown on this scan, shown as "could not check", never as none. */
    fun recordUnavailable(tenant: Tenant, job: ScanJob, reason: String) {
        repo.save(tenant.id, job.id, AddOnScanRecord(false, AddOnProducts.IDS.toSet(), emptySet(), 0, reason), emptyList())
    }
}

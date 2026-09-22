package com.licencereclaim.scan

import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.savings.PlanType
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * Rebuilds `savings_line` for a tenant's latest job after an admin declares a price override
 * (Task 18) -- see the constructor-injection sites for why this exists at all:
 * [com.licencereclaim.api.SavingsController] reconstructs its figure by reading
 * `savings_line`'s persisted `monthly_amount_minor`/`price_provenance` columns directly
 * ([ScanResultRepository.savingsLines]) rather than re-resolving price live through
 * [PricingEngine] on every read -- those amounts are frozen at scan time. Without this,
 * `PUT /api/v1/tenant/prices/{skuId}` would leave every already-scanned job's savings figure
 * unchanged until the next rescan, breaking the "the savings number is a real number" rule
 * (CLAUDE.md rule 3) the moment a file or screen is left open across an override.
 *
 * `PUT /api/v1/tenant/plan` needs no equivalent call: [com.licencereclaim.api.SavingsController]
 * reads `tenant.plan_type` fresh on every request rather than a value baked into a persisted
 * row, so a plan change is visible immediately with no recompute.
 *
 * Deliberately scoped to only the tenant's most recent job ([ScanJobRepository.latest]), and
 * only when that job actually reached stage 2 ([ScanStatus.COMPLETE] or [ScanStatus.PARTIAL])
 * -- a QUEUED/ROSTER_READY job has no `dormancy_verdict` rows to reprice, and a FAILED job has
 * had its result rows deleted already (Task 15).
 */
@Component
class SavingsRecomputeService(
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
    private val prices: SkuPriceRepository,
    private val pricingEngine: PricingEngine,
) {

    /**
     * The entry point [com.licencereclaim.api.TenantSettingsController.updatePrice] calls --
     * the write and its recompute are one [Transactional] unit (fix round finding 2), so a
     * throw partway through the recompute rolls the just-declared override back too. Without
     * this boundary, [SkuPriceRepository.upsertOverride] auto-commits on its own statement and
     * a later failure in [recomputeLatestJob] would leave the admin's declared price durably
     * stored while `savings_line` kept serving the stale figure it was supposed to replace --
     * a declared price and a served figure that silently disagree, with no rollback and no
     * repair path, discoverable only as a bare 500 with no indication anything was left
     * inconsistent. Batch 2 already paid down exactly this class of risk for stage 2's own
     * persistence (see [ScanResultRepository.saveScanResults]'s KDoc); the settings path gets
     * the same treatment here.
     */
    @Transactional
    fun applyPriceOverride(tenant: Tenant, skuId: String, price: Money, declaredBy: String, asOf: LocalDate = LocalDate.now()) {
        prices.upsertOverride(tenant.id, skuId, price, declaredBy)
        recomputeLatestJob(tenant, asOf)
    }

    fun recomputeLatestJob(tenant: Tenant, asOf: LocalDate = LocalDate.now()) {
        val job = jobs.latest(tenant.id) ?: return
        if (job.status != ScanStatus.COMPLETE && job.status != ScanStatus.PARTIAL) return

        val dormantSeatIds = results.verdicts(tenant.id, job.id)
            .filter { it.state == DormancyState.DORMANT }
            .map { it.seatId }
            .toSet()

        val overrides = prices.overrides(tenant.id)
        val listPrices = prices.listPrices(tenant.currency, asOf)
        val skusBySeat = results.seatLicenceSkus(tenant.id, job.id)

        val lines = dormantSeatIds.flatMap { seatId ->
            skusBySeat[seatId].orEmpty().map { skuId ->
                pricingEngine.price(seatId, skuId, tenant.currency, overrides, listPrices, asOf)
            }
        }

        results.saveSavingsLines(tenant.id, job.id, lines, tenant.planType != PlanType.ANNUAL_COMMITMENT)
    }
}

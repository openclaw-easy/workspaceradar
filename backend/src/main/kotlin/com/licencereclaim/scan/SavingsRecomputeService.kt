package com.licencereclaim.scan

import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.savings.PlanType
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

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
 * Which jobs: the tenant's latest finished one (what the screens show) and any scan still in
 * flight. A running scan loaded its prices when it started, so an override declared meanwhile
 * would otherwise reach neither; [ScanOrchestrator] also re-runs [recompute] on its own job
 * just before finishing, which closes the rest of that window. A FAILED job has had its result
 * rows deleted already (Task 15) and is skipped.
 *
 * What: everything priced from `sku_price` and overrides -- the dormant seats' savings lines,
 * the roster's committed monthly spend (shown beside them, so repricing one without the other
 * could show more money idle than the domain spends), and the AI seat view's prices.
 */
@Component
class SavingsRecomputeService(
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
    private val prices: SkuPriceRepository,
    private val pricingEngine: PricingEngine,
    private val aiSeats: AiSeatRepository,
    private val tenants: TenantRepository,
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
        recomputeCurrent(tenant, asOf)
    }

    /**
     * The reverse of [applyPriceOverride] (audit B20), reaching the same figures the same way.
     * [Transactional] for the same reason: without it the delete committed on its own, and
     * the recompute ran unlocked, able to interleave with a scan's own repricing.
     */
    @Transactional
    fun clearPriceOverride(tenant: Tenant, skuId: String, asOf: LocalDate = LocalDate.now()) {
        prices.deleteOverride(tenant.id, skuId)
        recomputeCurrent(tenant, asOf)
    }

    /**
     * Declares the currency the tenant is billed in, and reprices **every kept scan** in it.
     *
     * Stored figures (savings lines, committed spend, AI seat prices) carry no currency of their
     * own on every table, and every reader labels them with `tenant.currency`. Repricing only the
     * latest scan, as a price override does, would leave History and older reports showing EUR
     * amounts under a USD label. So all of them are repriced, in one transaction: a list price
     * exists only in the currency it was published in, so a licence with no price in the new
     * currency becomes UNPRICED (an em dash), never a converted guess. Declared rates in the old
     * currency no longer apply and are removed.
     *
     * The caller refuses this while a scan runs: its pipeline read the old currency when it
     * started and would write figures in it after this returned.
     */
    @Transactional
    fun changeCurrency(tenant: Tenant, currency: Currency, asOf: LocalDate = LocalDate.now()) {
        if (currency == tenant.currency) return
        tenants.updateCurrency(tenant.id, currency)
        prices.deleteOverridesNotIn(tenant.id, currency)
        val repriced = tenant.copy(currency = currency)
        jobs.repriceableIds(tenant.id).forEach { recompute(repriced, it, asOf) }
    }

    private fun recomputeCurrent(tenant: Tenant, asOf: LocalDate) {
        listOfNotNull(jobs.latestFinished(tenant.id), jobs.inFlight(tenant.id))
            .map { it.id }
            .distinct()
            .forEach { recompute(tenant, it, asOf) }
    }

    /**
     * Re-resolves every price [jobId] holds against the current list prices and overrides.
     * Runs under a row lock on the job ([ScanJobRepository.lockForRepricing]), so two
     * recomputes -- or a recompute and the pipeline's own save -- cannot interleave.
     */
    @Transactional
    fun recompute(tenant: Tenant, jobId: UUID, asOf: LocalDate = LocalDate.now()) {
        val job = jobs.lockForRepricing(tenant.id, jobId) ?: return
        val overrides = prices.overrides(tenant.id)
        val listPrices = prices.listPrices(tenant.currency, asOf)
        fun price(seatId: UUID, skuId: String) =
            pricingEngine.price(seatId, skuId, tenant.currency, overrides, listPrices, asOf)

        val skusBySeat = results.seatLicenceSkus(tenant.id, job.id)

        // No roster yet means no committed figure to replace; RosterStage will write it.
        if (job.status != ScanStatus.QUEUED) {
            val (committed, unpricedSeats) = committedSpend(
                skusBySeat.flatMap { (seatId, skus) -> skus.map { price(seatId, it) } },
                tenant.currency,
            )
            jobs.updateCommitted(tenant.id, job.id, committed?.minorUnits, unpricedSeats)
        }

        val dormantSeatIds = results.verdicts(tenant.id, job.id)
            .filter { it.state == DormancyState.DORMANT }
            .map { it.seatId }
        val lines = dormantSeatIds.flatMap { seatId -> skusBySeat[seatId].orEmpty().map { price(seatId, it) } }
        results.saveSavingsLines(tenant.id, job.id, lines, tenant.planType != PlanType.ANNUAL_COMMITMENT)

        aiSeats.seatSkus(tenant.id, job.id).forEach { (seatId, skuId) ->
            val priced = price(seatId, skuId)
            aiSeats.reprice(tenant.id, job.id, seatId, skuId, priced.monthlyAmount?.minorUnits, tenant.currency, priced.provenance)
        }
    }
}

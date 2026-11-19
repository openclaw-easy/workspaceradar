package com.licencereclaim.scan

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.ScanJob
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
 * `PUT /api/v1/tenant/plan` reprices too ([changePlan]), since 2026-10-10: which figures are
 * realisable is still read from `tenant.plan_type` on every request, but the *price* is not --
 * a FLEXIBLE tenant is priced at Google's Flexible list price and everyone else at the annual
 * one ([SkuPriceRepository.listPrices]), and stored amounts are frozen at scan time.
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
 *
 * **One currency at a time** (audit 2026-10-10, finding 3). Stored amounts carry the currency
 * they were priced in only implicitly, so every entry point here takes the per-tenant lock job
 * creation takes ([ScanJobRepository.lockTenant]) and reads the tenant *under it*, never a
 * [Tenant] its caller read earlier. Before, a currency change could interleave with a price
 * override or a scan's start, and EUR minor units were stored or shown as USD.
 */
@Component
class SavingsRecomputeService(
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
    private val prices: SkuPriceRepository,
    private val pricingEngine: PricingEngine,
    private val aiSeats: AiSeatRepository,
    private val addOns: AddOnRepository,
    private val tenants: TenantRepository,
    private val calendar: BusinessCalendar,
    /** What repeats these figures elsewhere: the agent's open proposals. */
    private val figuresChanged: List<FiguresChangedListener> = emptyList(),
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
     *
     * The price's currency is checked against the tenant's as read under the lock: a currency
     * change that landed after the caller's own check would otherwise store an EUR rate on a USD
     * tenant and reprice its latest scan in EUR under a USD label.
     */
    @Transactional
    fun applyPriceOverride(tenantId: UUID, skuId: String, price: Money, declaredBy: String) {
        val tenant = lockedTenant(tenantId)
        if (price.currency != tenant.currency) throw PriceCurrencyMismatchException(price.currency, tenant.currency)
        prices.upsertOverride(tenant.id, skuId, price, declaredBy)
        recomputeCurrent(tenant, calendar.today())
        tell(tenant.id)
    }

    /**
     * The reverse of [applyPriceOverride] (audit B20), reaching the same figures the same way.
     * [Transactional] for the same reason: without it the delete committed on its own, and
     * the recompute ran unlocked, able to interleave with a scan's own repricing.
     */
    @Transactional
    fun clearPriceOverride(tenantId: UUID, skuId: String) {
        val tenant = lockedTenant(tenantId)
        prices.deleteOverride(tenant.id, skuId)
        recomputeCurrent(tenant, calendar.today())
        tell(tenant.id)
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
     * Refused while a scan runs, which is returned so the caller can name it: its pipeline
     * would write figures in the old currency after this returned. The check is made here,
     * under the tenant lock, not by the caller beforehand: a scan created between the two would
     * otherwise slip through. Returns null when the change was made (or was no change).
     */
    @Transactional
    fun changeCurrency(tenantId: UUID, currency: Currency): ScanJob? {
        val tenant = lockedTenant(tenantId)
        jobs.inFlight(tenantId)?.let { return it }
        if (currency == tenant.currency) return null
        tenants.updateCurrency(tenant.id, currency)
        prices.deleteOverridesNotIn(tenant.id, currency)
        repriceAll(tenant.copy(currency = currency), calendar.today())
        tell(tenant.id)
        return null
    }

    /**
     * Declares the tenant's plan and renewal date, and -- when the plan type changes -- reprices
     * **every kept scan** at the new plan's list price, as [changeCurrency] does for a currency:
     * stored figures carry no plan of their own, and the dashboard, History and the reports all
     * describe them by the tenant's current plan, so repricing only the latest scan would leave
     * older ones priced at the other plan's rate under this plan's note.
     *
     * Unlike a currency change it is not refused while a scan runs: the running scan is repriced
     * here like any other, and [repriceFinishing] re-reads the tenant under this same lock before
     * the scan is published, so its final figures are at the new plan's price either way -- the
     * reasoning a price override already relies on ([applyPriceOverride]).
     */
    @Transactional
    fun changePlan(tenantId: UUID, planType: PlanType, renewalDate: LocalDate?) {
        val tenant = lockedTenant(tenantId)
        tenants.updatePlan(tenant.id, planType, renewalDate)
        // A new date alone reprices nothing, but an open proposal's sentence names it.
        if (planType != tenant.planType) repriceAll(tenant.copy(planType = planType), calendar.today())
        tell(tenant.id)
    }

    /**
     * Reprices every kept scan of a tenant at today's list prices for its plan, under the tenant
     * lock. For when the list prices themselves gained a plan: the first Flexible rows (seeded
     * 2026-10-10) would otherwise reach a Flexible tenant's figures only at its next scan, while
     * every screen already said they were Flexible prices ([FlexibleListPriceRollout]).
     */
    @Transactional
    fun repriceAllKept(tenantId: UUID) {
        repriceAll(lockedTenant(tenantId), calendar.today())
        tell(tenantId)
    }

    private fun tell(tenantId: UUID) = figuresChanged.forEach { it.figuresChanged(tenantId) }

    private fun repriceAll(tenant: Tenant, asOf: LocalDate) {
        jobs.repriceableIds(tenant.id).forEach { recompute(tenant, it, asOf) }
    }

    /**
     * A scan's last repricing before it is marked finished ([ScanOrchestrator]): the job's own
     * stages priced with the tenant read when it started, so this re-reads it under the lock and
     * reprices everything in that one currency -- the same one [ScanResultRepository.saveSavingsLines]
     * labels the lines with. The job is still in flight afterwards, so no currency change can
     * land before it finishes.
     */
    @Transactional
    fun repriceFinishing(tenantId: UUID, jobId: UUID, asOf: LocalDate) {
        recompute(lockedTenant(tenantId), jobId, asOf)
    }

    // No default arguments read [calendar] on these @Transactional methods: Kotlin evaluates a
    // default on the Spring proxy, whose fields are null. The day is taken inside the body.
    private fun lockedTenant(tenantId: UUID): Tenant {
        jobs.lockTenant(tenantId)
        return tenants.find(tenantId) ?: error("no tenant $tenantId")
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
    fun recompute(tenant: Tenant, jobId: UUID, asOf: LocalDate) {
        val job = jobs.lockForRepricing(tenant.id, jobId) ?: return
        val overrides = prices.overrides(tenant.id)
        val listPrices = prices.listPrices(tenant.currency, tenant.planType, asOf)
        fun price(seatId: UUID, skuId: String) =
            pricingEngine.price(seatId, skuId, tenant.currency, overrides, listPrices, asOf)

        val skusBySeat = results.seatLicenceSkus(tenant.id, job.id)

        // No roster yet means no committed figure to replace; RosterStage will write it. The
        // seat count is what markRosterReady writes with it, so a job that failed before its
        // roster finished (some seat_licence rows, no figure) is left without one too.
        if (job.seatCount != null) {
            val (committed, unpricedSeats) = committedSpend(
                skusBySeat.flatMap { (seatId, skus) -> skus.map { price(seatId, it) } },
                tenant.currency,
            )
            jobs.updateCommitted(tenant.id, job.id, committed?.minorUnits, unpricedSeats)
        }
        // A FAILED job's stage-2 rows were cleared with the failure; the committed figure is all
        // it kept, and all there is to reprice (audit 2026-10-10, finding 4).
        if (job.status == ScanStatus.FAILED) return

        val dormantSeatIds = results.verdicts(tenant.id, job.id)
            .filter { it.state == DormancyState.DORMANT }
            .map { it.seatId }
        val lines = dormantSeatIds.flatMap { seatId -> skusBySeat[seatId].orEmpty().map { price(seatId, it) } }
        results.saveSavingsLines(tenant.id, job.id, lines, tenant.planType != PlanType.ANNUAL_COMMITMENT)

        aiSeats.seatSkus(tenant.id, job.id).forEach { (seatId, skuId) ->
            val priced = price(seatId, skuId)
            aiSeats.reprice(tenant.id, job.id, seatId, skuId, priced.monthlyAmount?.minorUnits, tenant.currency, priced.provenance)
        }
        addOns.seatSkus(tenant.id, job.id).forEach { (seatId, skuId) ->
            val priced = price(seatId, skuId)
            addOns.reprice(tenant.id, job.id, seatId, skuId, priced.monthlyAmount?.minorUnits, tenant.currency, priced.provenance)
        }
    }
}

/** A declared price in a currency the tenant is not (or, after a concurrent change, no longer) billed in. */
class PriceCurrencyMismatchException(val declared: Currency, val tenantCurrency: Currency) :
    RuntimeException("price override currency $declared does not match tenant currency $tenantCurrency")

package com.licencereclaim.agent

import com.licencereclaim.insight.InsightPricing
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.scan.FiguresChangedListener
import org.springframework.stereotype.Component
import java.time.Clock
import java.util.UUID

/**
 * Keeps what an open release says true (Rules 3 and 9; CLAUDE.md §6 risk 1). A proposal stores its figure, currency,
 * provenance, realisability and sentence (storage check and what a suspended account holds included) when it is made, and its key keeps it from being made again, so without this
 * it outlives the plan, the currency and the price it was worded for, and the email prints an old figure as new.
 *
 * Runs on every change of those ([FiguresChangedListener]) and on every scan ([AgentScanHook]), under the tenant lock.
 * Priced by the engine the dashboard uses. A release the rules made that has no price left is withdrawn: the rules
 * propose only what has a figure, and `SKIPPED_CHANGED` carries no cool-down, so a later scan proposes it again once it
 * has one. One the admin made stays, without a figure, saying so, as it would have been made. An APPROVED row is left:
 * it records what the admin approved, until the admin decides again on a plan that changed ([repriceApproved], ruling 659).
 *
 * A scheduled approval is the one exception (scheduled actions spec §3.4, ruling 609): its figure stays, but a plan type, or an
 * annual renewal date, other than the one it was scheduled under holds it PLAN_CHANGED at once, so Home and the briefing say so
 * before the date. A currency or price change does not.
 */
@Component
class OpenProposalFigures(
    private val props: AgentProperties,
    private val tenants: TenantRepository,
    private val proposals: ProposalRepository,
    private val findings: FindingRepository,
    private val results: ScanResultRepository,
    private val pricing: InsightPricing,
    private val storage: DomainStorageReader,
    private val clock: Clock = Clock.systemUTC(),
) : FiguresChangedListener {

    /** The caller holds the tenant lock, with the plan already written (`SavingsRecomputeService`). */
    override fun figuresChanged(tenantId: UUID) {
        // Before the enabled check: a hold only keeps a schedule from running, which is always the safe side.
        tenants.find(tenantId)?.let { proposals.holdPlanChanged(tenantId, it.planType, it.renewalDate) }
        if (props.enabled) refresh(tenantId)
    }

    /** The caller holds the tenant lock. The tenant is read here, under it. */
    fun refresh(tenantId: UUID) {
        val tenant = tenants.find(tenantId) ?: return
        val rows = proposals.openReleases(tenantId)
        if (rows.isEmpty()) return
        val now = clock.instant()
        val priced = pricing.priced(tenant, rows.map { it.subjectId!! to it.skuId!! })
        val (kept, withdrawn) = rows.partition { p -> priced.getValue(p.subjectId!! to p.skuId!!).monthlyAmount != null || p.createdVia != CreatedVia.RULES }
        withdrawn.forEach { proposals.skipOpen(tenantId, it.id, now) }
        // After the withdrawals, and read fresh: what is left open, an approval among them, is what would leave the pool together.
        val inputs = inputs(tenant, kept, priced)
        for (p in kept) {
            val f = inputs.figureOf(p)
            proposals.rewriteOpenFigure(tenantId, p.id, f.monthlyMinor, f.currency, f.provenance, f.realisable, f.explanation)
        }
    }

    /**
     * Ruling 659: what release [p] would say of its money under [tenant]'s plan now, priced as [refresh] prices an open one; null
     * for anything but a release with a seat and a SKU. A read: the dialog that confirms a plan-changed schedule says what waiting
     * costs on the plan declared now, not on the one it was approved under.
     */
    fun current(tenant: Tenant, p: Proposal): Figure? = current(tenant, listOf(p))[p.id]

    /**
     * [current] for a page of rows from one set of reads (ruling 664): one pricing, one SKU-name, one findings, one storage and one
     * open-keys read, however many rows. Keyed by proposal id; a row that is not a release with a seat and a SKU is left out.
     */
    fun current(tenant: Tenant, rows: List<Proposal>): Map<UUID, Figure> {
        val releases = rows.filter { it.kind == ProposalKind.RELEASE_LICENCE && it.subjectId != null && it.skuId != null }
        if (releases.isEmpty()) return emptyMap()
        val priced = pricing.priced(tenant, releases.map { it.subjectId!! to it.skuId!! })
        val inputs = inputs(tenant, releases, priced)
        return releases.associate { it.id to inputs.figureOf(it) }
    }

    /**
     * Ruling 659: an APPROVED release's figure rewritten at [tenant]'s plan now, when the admin confirms or changes the date of a
     * schedule whose plan changed (or runs it now). That decision is made on the plan declared now, so the approval records the
     * figure it now stands for. The caller holds the tenant lock. False when it is not a release or not APPROVED.
     */
    fun repriceApproved(tenant: Tenant, p: Proposal): Boolean {
        val f = current(tenant, p) ?: return false
        return proposals.rewriteApprovedFigure(tenant.id, p.id, f.monthlyMinor, f.currency, f.provenance, f.realisable, f.explanation)
    }

    /** What a release says of its money: the figure, its currency and provenance, when it is realisable, and the sentence. */
    data class Figure(val monthlyMinor: Long?, val currency: Currency?, val provenance: PriceProvenance?, val realisable: Realisable, val explanation: String)

    private fun inputs(tenant: Tenant, rows: List<Proposal>, priced: Map<Pair<UUID, String>, PricedLicence>) = Inputs(
        tenant,
        results.skuNamesForTenant(tenant.id),
        findings.byIds(tenant.id, rows.flatMap { it.findingIds }).associateBy { it.id },
        priced,
        storage.forLatestScan(tenant.id),
        StorageCheck.releasesBySku(proposals.openKeys(tenant.id)),
    )

    private class Inputs(
        val tenant: Tenant,
        val names: Map<String, String>,
        val rested: Map<UUID, Finding>,
        val priced: Map<Pair<UUID, String>, PricedLicence>,
        val measured: DomainStorage?,
        val releases: Map<String, Int>,
    ) {
        fun figureOf(p: Proposal): Figure {
            val sku = p.skuId!!
            val line = priced.getValue(p.subjectId!! to sku)
            val minor = line.monthlyAmount?.minorUnits
            val idle = p.findingIds.mapNotNull(rested::get)
            // An add-on release (spec 2026-11-19 §3) keeps its own sentence: no storage claim, no never-signed-in fact, its holder's reason.
            val addOn = idle.firstOrNull { it.kind == FindingKind.ADDON_ON_IDLE_SEAT }
            val sentence = if (addOn != null) {
                ProposalText.addOnRelease(
                    addOn.details["holder"] as? String, addOn.details["daysInactive"]?.toString(), names[sku] ?: sku, minor, tenant.currency,
                )
            } else {
                ProposalText.release(
                    idle.any { it.kind == FindingKind.SUSPENDED_STILL_LICENSED }, idle.firstNotNullOfOrNull { it.details["daysInactive"]?.toString() },
                    names[sku] ?: sku, minor, tenant.currency, tenant.planType, tenant.renewalDate, StorageCheck.afterRelease(measured, sku, releases[sku] ?: 1), ProposalText.heldMb(idle), ProposalText.neverSignedIn(idle),
                )
            }
            return Figure(
                minor, minor?.let { tenant.currency }, line.provenance.takeIf { minor != null && it != PriceProvenance.UNPRICED },
                // Ruling 194: an add-on's plan is not the tenant's.
                if (addOn != null) ProposalRules.addOnRealisable(minor) else ProposalRules.realisable(tenant.planType, minor),
                (if (p.createdVia == CreatedVia.ADMIN) ProposalDecisionService.BY_YOU else "") + sentence,
            )
        }
    }
}

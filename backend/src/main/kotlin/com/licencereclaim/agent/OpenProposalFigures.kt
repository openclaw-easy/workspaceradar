package com.licencereclaim.agent

import com.licencereclaim.insight.InsightPricing
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.persistence.TenantRepository
import com.licencereclaim.pricing.PriceProvenance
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
 * it records what the admin approved. The same pass keeps a departed user's review true: its "act by" date can pass while it is open.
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

    override fun figuresChanged(tenantId: UUID) {
        if (props.enabled) refresh(tenantId)
    }

    /** The caller holds the tenant lock. The tenant is read here, under it. */
    fun refresh(tenantId: UUID) {
        val tenant = tenants.find(tenantId) ?: return
        refreshReleases(tenant)
        refreshDepartedReviews(tenant)
    }

    /** A departed user's review stays open past its finding, and can be snoozed past its date: "act by" a day gone by would be false. */
    private fun refreshDepartedReviews(tenant: Tenant) {
        val rows = proposals.openDepartedReviews(tenant.id)
        if (rows.isEmpty()) return
        val today = clock.instant().atZone(tenant.timeZone).toLocalDate()
        val rested = findings.byIds(tenant.id, rows.flatMap { it.findingIds }).associateBy { it.id }
        for (p in rows) {
            val goneAfter = p.findingIds.mapNotNull(rested::get).firstNotNullOfOrNull(ProposalText::goneAfter) ?: continue
            proposals.rewriteOpenExplanation(tenant.id, p.id, ProposalText.userGone(goneAfter, today))
        }
    }

    private fun refreshReleases(tenant: Tenant) {
        val tenantId = tenant.id
        val rows = proposals.openReleases(tenantId)
        if (rows.isEmpty()) return
        val now = clock.instant()
        val names = results.skuNamesForTenant(tenantId)
        val rested = findings.byIds(tenantId, rows.flatMap { it.findingIds }).associateBy { it.id }
        val priced = pricing.priced(tenant, rows.map { it.subjectId!! to it.skuId!! })
        val measured = storage.forLatestScan(tenantId)
        val (kept, withdrawn) = rows.partition { p -> priced.getValue(p.subjectId!! to p.skuId!!).monthlyAmount != null || p.createdVia != CreatedVia.RULES }
        withdrawn.forEach { proposals.skipOpen(tenantId, it.id, now) }
        // After the withdrawals, and read fresh: what is left open, an approval among them, is what would leave the pool together.
        val releases = StorageCheck.releasesBySku(proposals.openKeys(tenantId))
        for (p in kept) {
            val sku = p.skuId!!
            val line = priced.getValue(p.subjectId!! to sku)
            val minor = line.monthlyAmount?.minorUnits
            val idle = p.findingIds.mapNotNull(rested::get)
            val sentence = ProposalText.release(
                idle.any { it.kind == FindingKind.SUSPENDED_STILL_LICENSED }, idle.firstNotNullOfOrNull { it.details["daysInactive"]?.toString() },
                names[sku] ?: sku, minor, tenant.currency, tenant.planType, tenant.renewalDate, StorageCheck.afterRelease(measured, sku, releases[sku] ?: 1), ProposalText.heldMb(idle),
            )
            proposals.rewriteOpenFigure(
                tenantId, p.id, minor, minor?.let { tenant.currency }, line.provenance.takeIf { minor != null && it != PriceProvenance.UNPRICED },
                ProposalRules.realisable(tenant.planType, minor),
                (if (p.createdVia == CreatedVia.ADMIN) ProposalDecisionService.BY_YOU else "") + sentence,
            )
        }
    }
}

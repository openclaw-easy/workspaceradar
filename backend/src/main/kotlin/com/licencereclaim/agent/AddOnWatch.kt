package com.licencereclaim.agent

import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.scan.DomainLicenceService
import org.springframework.stereotype.Component

/**
 * One add-on on an idle account, its SKU priced as it is now (ruling 196): the declared rate, else a list price, else none.
 * [monthlyMinor] is in the tenant's currency: [DomainLicenceService.skuPrices] prices in nothing else.
 */
data class AddOnWatchLine(val finding: Finding, val monthlyMinor: Long?, val provenance: PriceProvenance)

/** Ruling 189: a figure only when every line is priced (a partial sum would understate); only a list price makes it an estimate. */
data class AddOnWatchFacts(val lines: List<AddOnWatchLine>) {
    val allPriced: Boolean get() = lines.all { it.monthlyMinor != null }
    val monthlyMinor: Long? get() = if (lines.isNotEmpty() && allPriced) lines.sumOf { it.monthlyMinor!! } else null
    val estimated: Boolean get() = allPriced && lines.any { it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE }
}

/**
 * Ruling 284: the add-ons on idle accounts Home counts, one rule for Home's watch line and Ask Radar. Open `ADDON_ON_IDLE_SEAT`
 * findings with Home's exclusions (open admin state, kind not ignored, seat not ignored: the same as `DomainProfile`'s idle list).
 */
@Component
class AddOnWatch(
    private val findings: FindingRepository,
    private val contexts: ProposalContexts,
    private val licences: DomainLicenceService,
) {
    fun read(tenant: Tenant): AddOnWatchFacts {
        val ignored = contexts.ignoredSeats(tenant.id)
        val ignoredKinds = contexts.ignoredKinds(tenant.id)
        val open = findings.open(tenant.id).filter {
            it.kind == FindingKind.ADDON_ON_IDLE_SEAT && it.kind !in ignoredKinds && it.adminState == AdminState.OPEN && it.subjectId != null && it.subjectId !in ignored
        }
        if (open.isEmpty()) return AddOnWatchFacts(emptyList())
        val price = licences.skuPrices(tenant)
        return AddOnWatchFacts(
            open.map { f ->
                val (minor, provenance) = f.skuId?.let(price) ?: (null to PriceProvenance.UNPRICED)
                AddOnWatchLine(f, minor, provenance)
            },
        )
    }
}

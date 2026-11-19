package com.licencereclaim.agent

import com.licencereclaim.api.dto.ProfileDto
import com.licencereclaim.api.dto.ProfileSeatDto
import com.licencereclaim.api.dto.ProfileSkuDto
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.scan.SavingsReader
import org.springframework.stereotype.Component

/**
 * The domain as the latest finished scan read it (step 3a, spec §3): licences by SKU, how many
 * seats were judged, the admins, the plan and the biggest idle seats. Every figure is read from
 * stored results and findings; nothing is computed by a model or sent to Google.
 */
@Component
class DomainProfile(
    private val jobs: ScanJobRepository,
    private val results: ScanResultRepository,
    private val savings: SavingsReader,
    private val findings: FindingRepository,
    private val contexts: ProposalContexts,
    private val seats: SeatRepository,
    private val addOns: AddOnRepository,
) {
    /** Null when the tenant has no finished scan. */
    fun read(tenant: Tenant): ProfileDto? {
        val job = jobs.latestFinished(tenant.id) ?: return null
        val names = results.skuNames(tenant.id, job.id)
        val skus = results.seatLicenceSkus(tenant.id, job.id).values.flatten()
            .groupingBy { it }.eachCount()
            .map { (id, n) -> ProfileSkuDto(id, names[id] ?: id, n) }
            .sortedWith(compareByDescending<ProfileSkuDto> { it.count }.thenBy { it.name })
        val summary = savings.read(tenant, job).summary
        val counts = findings.countsByKind(tenant.id)
        val ignored = contexts.ignoredSeats(tenant.id)
        val idle = findings.open(tenant.id)
            .filter { it.kind in FindingKind.IDLE_KINDS && it.adminState == AdminState.OPEN && it.subjectId != null && it.subjectId !in ignored && it.holdsLicence }
            .sortedWith(idleOrder(tenant.currency))
            .take(MAX_IDLE)
        val emails = if (idle.isEmpty()) emptyMap() else seats.emails(tenant.id)
        val addOnLines = addOns.scan(tenant.id, job.id)?.takeIf { it.fetched }?.let { addOns.licences(tenant.id, job.id) }.orEmpty()
        val archivedIds = if (addOnLines.isEmpty()) emptySet() else seats.archivedIds(tenant.id)
        val archived = addOnLines.filter { AddOnProducts.isArchivedInventory(it, archivedIds) }
            .groupBy { it.skuId }
            .map { (sku, ls) -> ProfileSkuDto(sku, ls.first().skuName, ls.map { it.seatId }.toSet().size) }
            .sortedWith(compareByDescending<ProfileSkuDto> { it.count }.thenBy { it.name })
        val vaultFormer = addOnLines.filter(AddOnProducts::isVaultFormerEmployee).map { it.seatId }.toSet().size
        return ProfileDto(
            answered = tenant.profileAnsweredAt != null,
            skus = skus,
            seats = summary?.let { it.activeSeatCount + it.dormantSeatCount + it.unknownSeatCount } ?: 0,
            notJudged = summary?.unknownSeatCount ?: 0,
            adminRoles = counts[FindingKind.ADMIN_ROLE] ?: 0,
            soleSuperAdmin = (counts[FindingKind.SOLE_SUPER_ADMIN] ?: 0) > 0,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
            idleSeats = idle.map { f ->
                val sku = f.skuId ?: (f.details["skuIds"] as? List<*>)?.firstOrNull()?.toString()
                ProfileSeatDto(f.subjectId!!, emails[f.subjectId] ?: "", sku?.let { names[it] ?: it }, f.monthlyMinor, f.currency?.name)
            },
            archived = archived,
            vaultFormerEmployees = vaultFormer,
        )
    }

    companion object {
        const val MAX_IDLE = 10

        /**
         * The biggest first, within the tenant's [currency]; figures in another currency (kept from before a currency change)
         * after them, never compared with them; unpriced last. Ties by key, so the list is stable.
         */
        fun idleOrder(currency: com.licencereclaim.money.Currency): Comparator<Finding> =
            compareBy<Finding> { if (it.monthlyMinor == null) 2 else if (it.currency == currency) 0 else 1 }
                .thenByDescending { it.monthlyMinor ?: -1L }
                .thenBy { it.key }

        /** False only when the finding says it lists no licence: a dormant seat holding none costs nothing to leave alone. */
        private val Finding.holdsLicence: Boolean get() = (details["skuIds"] as? List<*>)?.isNotEmpty() ?: true
    }
}

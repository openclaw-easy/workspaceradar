package com.licencereclaim.agent

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.dormancy.DormancyVerdict
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.hygiene.SeatHygiene
import com.licencereclaim.config.FeatureGates
import com.licencereclaim.persistence.AddOnRepository
import com.licencereclaim.persistence.AddOnScanRecord
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Builds the [ProposalContext] for a finished scan from stored rows, the one way: the scan hook's
 * rules and a proposal the admin makes in the app judge a seat from the same facts
 * ([ProposalRules.seatBlocker]).
 */
@Component
class ProposalContexts(
    private val prefs: AgentPreferenceRepository,
    private val proposals: ProposalRepository,
    private val credentials: CredentialRepository,
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val findings: FindingRepository,
    private val hygiene: HygieneRepository,
    private val props: AgentProperties,
    private val storage: DomainStorageReader,
    private val addOns: AddOnRepository,
    private val prices: SkuPriceRepository,
    private val gates: FeatureGates = FeatureGates(props),
) {
    /** The context of a scan that has already been reconciled, from stored rows alone, for a proposal the admin makes. */
    fun forFinishedScan(tenant: Tenant, job: ScanJob, now: Instant, today: LocalDate): ProposalContext =
        forWriteCheck(tenant, job, now, today).copy(domainStorage = storage.forScan(tenant.id, job.id))

    /** The same for the check at the moment of acting ([ActionExecutor]), which words no sentence and so reads no storage. */
    fun forWriteCheck(tenant: Tenant, job: ScanJob, now: Instant, today: LocalDate): ProposalContext {
        val hygieneSeats = if (hygiene.scan(tenant.id, job.id)?.fetched == true) hygiene.seats(tenant.id, job.id) else emptyList()
        return context(tenant, job, findings.open(tenant.id), results.verdicts(tenant.id, job.id), hygieneSeats, now, today)
    }

    /** For the scan hook, whose rules word the sentences. The add-on read is read once and feeds both of its facts. */
    fun build(
        tenant: Tenant, job: ScanJob, findings: List<Finding>, verdicts: List<DormancyVerdict>, hygiene: List<SeatHygiene>,
        now: Instant, today: LocalDate,
    ): ProposalContext {
        val addOnScan = addOns.scan(tenant.id, job.id)
        return context(tenant, job, findings, verdicts, hygiene, now, today).copy(
            domainStorage = storage.forScan(tenant.id, job.id),
            raisedReviews = proposals.reviewFindingIdsSince(tenant.id, now.minus(Duration.ofDays(ProposalRules.REVIEW_MEMORY_DAYS))),
            archivedUser = archivedUserFacts(tenant, job, addOnScan),
            addOnProductsRead = addOnScan?.readProducts.orEmpty(),
        )
    }

    /** Spec 2026-11-19 (admin log) §4: who already holds an Archived User licence on this scan, whether product 101034 was read, and the admin's prices. */
    private fun archivedUserFacts(tenant: Tenant, job: ScanJob, scan: AddOnScanRecord?): ArchivedUserFacts {
        val fetched = scan != null && scan.fetched
        val read = AddOnProducts.ARCHIVED_USER in scan?.readProducts.orEmpty()
        val holders = if (fetched) addOns.licences(tenant.id, job.id).filter { it.productId == AddOnProducts.ARCHIVED_USER }.map { it.seatId }.toSet() else emptySet()
        // Rule 3: only the admin's own price, in the tenant's currency; never a list price or a third party's figure.
        val declared = prices.overrides(tenant.id).values
            .filter { it.monthlyPrice.currency == tenant.currency && it.skuId in AddOnProducts.ARCHIVED_USER_SKU_NAMES }
            .associate { it.skuId to it.monthlyPrice.minorUnits }
        return ArchivedUserFacts(tenant.currency, declared, holders, holders.size.takeIf { read })
    }

    private fun context(
        tenant: Tenant, job: ScanJob, findings: List<Finding>, verdicts: List<DormancyVerdict>, hygiene: List<SeatHygiene>,
        now: Instant, today: LocalDate,
    ): ProposalContext {
        val adminEmail = credentials.adminEmail(tenant.id)?.trim()?.lowercase()
        val emails = seats.emails(tenant.id)
        return ProposalContext(
            findings = findings,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
            // The Directory's own flags (the roster, which every finished scan has read), this scan's roles, and any role
            // a still-open finding records: a scan that could not read the hygiene report must not lose the protection.
            adminSeats = seats.adminSeatIds(tenant.id) + hygiene.filter { it.admin == true }.map { it.seatId } +
                findings.filter { it.kind == FindingKind.ADMIN_ROLE && it.open }.mapNotNull { it.subjectId },
            connectedAdminSeat = adminEmail?.let { a -> emails.entries.firstOrNull { it.value.trim().lowercase() == a }?.key },
            ignoredSeats = ignoredSeats(tenant.id),
            ignoredKinds = ignoredKinds(tenant.id),
            openProposalKeys = proposals.openKeys(tenant.id),
            recentlyDeclinedKeys = proposals.declinedKeysSince(tenant.id, now.minus(Duration.ofDays(ProposalRules.DECLINE_COOLDOWN_DAYS))),
            suspendedSeats = verdicts.filter { it.suspended }.map { it.seatId }.toSet(),
            activeSeats = verdicts.filter { it.state == DormancyState.ACTIVE }.map { it.seatId }.toSet(),
            degradedSeats = verdicts.filter { it.confidence == Confidence.DEGRADED }.map { it.seatId }.toSet(),
            skuNames = results.skuNames(tenant.id, job.id),
            thisScanJobId = job.id,
            today = today,
            suspensionsEnabled = gates.suspensions(tenant),
            securityReads = gates.securityReads(tenant),
            driveSharing = gates.driveSharing(tenant),
            mobileDevices = gates.mobileDevices(tenant),
            groupsAudit = gates.groupsAudit(tenant),
            seatEmails = emails,
        )
    }

    /** The seats the admin said to leave alone, by address or by org unit. The rules and the briefing read the same ones. */
    fun ignoredSeats(tenantId: UUID): Set<UUID> = prefs.ignoredSeats(tenantId) + ignoredByOu(tenantId, prefs.ignoredOus(tenantId))

    fun ignoredKinds(tenantId: UUID): Set<FindingKind> = prefs.ignoredKinds(tenantId)

    private fun ignoredByOu(tenantId: UUID, ous: Set<String>): Set<UUID> =
        if (ous.isEmpty()) emptySet() else seats.idsInOrgUnits(tenantId, ous)
}

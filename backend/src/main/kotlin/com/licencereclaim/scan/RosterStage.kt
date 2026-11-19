package com.licencereclaim.scan

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.google.matchedToDirectory
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.EvidenceRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.pricing.PricingEngine
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * The result of stage 1. [monthlyCommitted] is committed spend -- the sum, across every
 * priced licence assignment on the roster right now, of what the tenant is paying for it.
 * It is deliberately NOT a savings figure: no dormancy verdict exists yet at this point in
 * the pipeline, so nothing here is "reclaimable". [unpricedSeats] counts seats whose every
 * licence resolved to [PriceProvenance.UNPRICED]; those seats contribute nothing to
 * [monthlyCommitted] and are reported separately rather than folded in as zero-value lines.
 *
 * [roster] carries the exact users and licence assignments this stage fetched, so stage 2 can
 * reuse them instead of re-fetching (Task 15 fix round 2, finding 1) -- one Google roster read
 * per scan, not two, and the committed figure and the savings figure are computed from the
 * same read rather than two reads that could disagree if a licence changed in between.
 */
data class RosterResult(
    val seatCount: Int,
    /** Null when no licence on the roster could be priced; see [committedSpend]. */
    val monthlyCommitted: Money?,
    val unpricedSeats: Int,
    val roster: Roster,
)

/**
 * Stage 1 of the scan pipeline (spec section 4's zero-friction promise): Directory and
 * Licensing both return in seconds, unlike the several usage-report samples dormancy needs,
 * so this stage publishes a real, priced committed-spend figure before any dormancy work
 * begins. Read-only against Google -- [GoogleWorkspaceClient] has no mutating method to
 * call in the first place.
 *
 * List prices and admin overrides are loaded once per run, not once per seat -- at fixture
 * scale (316 seats) a per-seat query would be 316 avoidable round trips on the exact path
 * the zero-friction promise depends on being fast.
 *
 * **A licence naming no Directory user is left out, and recorded** (2026-10-10 audit). Licensing
 * lags Directory after a rename or a delete, so one assignment can name an address no user has
 * any more. That used to fail the whole stage, on the reasoning that dropping it would silently
 * understate committed spend. In practice it left the admin with no figure at all, on every
 * rescan, until Google caught up. Now such a licence is never priced and never judged -- there is
 * no seat to put it on -- and it is not silent: the excluded assignments are written to the
 * scan's evidence (`licensing` / [UNMATCHED_EVIDENCE_ENDPOINT]) next to the Licensing responses
 * they came from (Rule 9), and the count is logged. Emails stay in the evidence, not the log.
 */
@Component
class RosterStage(
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val prices: SkuPriceRepository,
    private val jobs: ScanJobRepository,
    private val pricingEngine: PricingEngine,
    private val evidence: EvidenceRepository,
) {
    private val log = LoggerFactory.getLogger(RosterStage::class.java)
    private val json = ObjectMapper()

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, asOf: LocalDate): RosterResult {
        val users = client.listUsers()
        val seatIdByUser = seats.upsertAll(tenant.id, users)

        val match = client.listLicenceAssignments().matchedToDirectory(users)
        if (match.unmatched.isNotEmpty()) recordUnmatched(tenant, job, match.unmatched)
        // Licensing can list one (user, SKU) twice, across pages while assignments change
        // (2026-10-10 audit). One licence is paid for once: counted once here, as the final
        // repricing and seat_licence already do.
        val assignments = match.matched.distinctBy { it.userId.lowercase() to it.skuId }
        results.saveLicences(tenant.id, job.id, seatIdByUser, assignments)

        val listPrices = prices.listPrices(tenant.currency, tenant.planType, asOf)
        val overrides = prices.overrides(tenant.id)

        val pricedLicences = assignments.map { assignment ->
            // Every matched assignment names a roster user, whose seat upsertAll just wrote; a
            // miss here is a bug in this stage, not Google lag, and still fails loudly.
            val seatId = seatIdByUser[assignment.userId]
                ?: error("no seat for a matched licence -- roster must be saved before pricing")
            pricingEngine.price(seatId, assignment.skuId, tenant.currency, overrides, listPrices, asOf)
        }

        val (monthlyCommitted, unpricedSeats) = committedSpend(pricedLicences, tenant.currency)

        // The committed figure lands on scan_job, not savings_line -- savings_line means one
        // thing only, a dormant seat's reclaimable licence line, written solely by
        // DormancyStage. Status and figures land in the same UPDATE (markRosterReady), so a
        // reader can never observe ROSTER_READY with the figures still missing, and can never
        // read a committed-spend row out of savings_line and mistake it for a saving.
        jobs.markRosterReady(
            tenant.id, job.id, seatIdByUser.size, monthlyCommitted?.minorUnits, unpricedSeats,
            archivedSkippedCount = users.count { it.archived },
        )

        return RosterResult(
            seatCount = seatIdByUser.size,
            monthlyCommitted = monthlyCommitted,
            unpricedSeats = unpricedSeats,
            roster = Roster(users, assignments),
        )
    }

    private fun recordUnmatched(tenant: Tenant, job: ScanJob, unmatched: List<LicenceAssignment>) {
        log.warn(
            "scan {} tenant {}: {} licence assignment(s) name no Directory user; left out of the scan, recorded as evidence",
            job.id, tenant.id, unmatched.size,
        )
        val body = unmatchedBody(
            unmatched,
            "Licensing names a user the Directory listing does not contain (renamed or deleted since); " +
                "these licences were not priced and not judged",
        )
        evidence.record(
            tenant.id, job.id, "licensing", UNMATCHED_EVIDENCE_ENDPOINT,
            json.writeValueAsString(mapOf("customerId" to tenant.googleCustomerId)), json.writeValueAsString(body), 200,
        )
    }

    companion object {
        /** The evidence endpoint name the excluded assignments are recorded under. */
        const val UNMATCHED_EVIDENCE_ENDPOINT = "licenseAssignments.unmatched"

        /**
         * The body of an [UNMATCHED_EVIDENCE_ENDPOINT] row. `assignments[].skuId` is what `ProposalRepository.UNMATCHED_SKU_IN_SCAN`
         * reads; the roster and the add-on stage each write their own row in this shape (ruling 188).
         */
        fun unmatchedBody(unmatched: List<LicenceAssignment>, reason: String): Map<String, Any> = mapOf(
            "excludedCount" to unmatched.size,
            "reason" to reason,
            "assignments" to unmatched.map {
                mapOf("userId" to it.userId, "productId" to it.productId, "skuId" to it.skuId, "skuName" to it.skuName)
            },
        )
    }
}

/**
 * Committed monthly spend across [priced] -- every licence on the roster -- and the count of
 * seats holding at least one licence that could not be priced. Shared by [RosterStage] and the
 * price-override recompute, so the figure means the same thing whichever of them wrote it last.
 *
 * **Null, not zero, when nothing could be priced.** A domain entirely on Enterprise or Frontline
 * (deliberately unpriced) used to show "Monthly licence spend 0.00" -- a confident figure for
 * something we do not know, the exact null-vs-zero case [com.licencereclaim.savings.SavingsEngine]
 * already guards. A roster with no licences at all does cost 0.00, and says so.
 *
 * The unpriced count uses SavingsEngine's rule -- *any* licence unpriced -- because that is
 * what the total leaves out: a seat with one priced and one unpriced licence is only partly in it.
 */
internal fun committedSpend(priced: List<PricedLicence>, currency: Currency): Pair<Money?, Int> {
    val amounts = priced.mapNotNull { it.monthlyAmount }
    val total = if (priced.isNotEmpty() && amounts.isEmpty()) null
    else amounts.fold(Money.zero(currency)) { sum, amount -> sum + amount }
    val unpricedSeats = priced.groupBy { it.seatId }
        .count { (_, licences) -> licences.any { it.provenance == PriceProvenance.UNPRICED } }
    return total to unpricedSeats
}

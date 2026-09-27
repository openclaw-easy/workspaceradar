package com.licencereclaim.scan

import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.google.keyedByDirectoryId
import com.licencereclaim.money.Currency
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricedLicence
import com.licencereclaim.pricing.PricingEngine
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
    val monthlyCommitted: Money,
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
 */
@Component
class RosterStage(
    private val seats: SeatRepository,
    private val results: ScanResultRepository,
    private val prices: SkuPriceRepository,
    private val jobs: ScanJobRepository,
    private val pricingEngine: PricingEngine,
) {

    fun run(tenant: Tenant, job: ScanJob, client: GoogleWorkspaceClient, asOf: LocalDate): RosterResult {
        val users = client.listUsers()
        val seatIdByUser = seats.upsertAll(tenant.id, users)

        val assignments = client.listLicenceAssignments().keyedByDirectoryId(users)
        results.saveLicences(tenant.id, job.id, seatIdByUser, assignments)

        val listPrices = prices.listPrices(tenant.currency, asOf)
        val overrides = prices.overrides(tenant.id)

        val pricedLicences = assignments.map { assignment ->
            // A licence naming a user absent from the roster (a deprovisioned account whose
            // licence assignment lingers, say) fails the whole stage rather than being
            // skipped. The alternative considered -- drop the row, note it in evidence, keep
            // going -- was rejected: a dropped licence would silently understate committed
            // spend, and a wrong money figure the admin cannot detect is worse than a scan
            // that visibly fails. A loud failure here is recoverable; a quiet one is not.
            val seatId = seatIdByUser[assignment.userId]
                ?: error("no seat for user ${assignment.userId} -- roster must be saved before pricing")
            pricingEngine.price(seatId, assignment.skuId, tenant.currency, overrides, listPrices, asOf)
        }

        val (monthlyCommitted, unpricedSeats) = committedSpend(pricedLicences, tenant.currency)

        // The committed figure lands on scan_job, not savings_line -- savings_line means one
        // thing only, a dormant seat's reclaimable licence line, written solely by
        // DormancyStage. Status and figures land in the same UPDATE (markRosterReady), so a
        // reader can never observe ROSTER_READY with the figures still missing, and can never
        // read a committed-spend row out of savings_line and mistake it for a saving.
        jobs.markRosterReady(
            tenant.id, job.id, seatIdByUser.size, monthlyCommitted.minorUnits, unpricedSeats,
            archivedSkippedCount = users.count { it.archived },
        )

        return RosterResult(
            seatCount = seatIdByUser.size,
            monthlyCommitted = monthlyCommitted,
            unpricedSeats = unpricedSeats,
            roster = Roster(users, assignments),
        )
    }
}

/**
 * Committed monthly spend across [priced] -- every licence on the roster -- and the count of
 * seats none of whose licences could be priced. Shared by [RosterStage] and the price-override
 * recompute, so the figure means the same thing whichever of them wrote it last.
 */
internal fun committedSpend(priced: List<PricedLicence>, currency: Currency): Pair<Money, Int> {
    val total = priced.mapNotNull { it.monthlyAmount }.fold(Money.zero(currency)) { sum, amount -> sum + amount }
    val unpricedSeats = priced.groupBy { it.seatId }
        .count { (_, licences) -> licences.all { it.provenance == PriceProvenance.UNPRICED } }
    return total to unpricedSeats
}

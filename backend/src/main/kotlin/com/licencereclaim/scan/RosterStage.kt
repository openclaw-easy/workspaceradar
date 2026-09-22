package com.licencereclaim.scan

import com.licencereclaim.google.GoogleWorkspaceClient
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.SkuPriceRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.pricing.PricingEngine
import com.licencereclaim.savings.PlanType
import org.springframework.stereotype.Component
import java.time.LocalDate

/**
 * The result of stage 1. [monthlyCommitted] is committed spend -- the sum, across every
 * priced licence assignment on the roster right now, of what the tenant is paying for it.
 * It is deliberately NOT a savings figure: no dormancy verdict exists yet at this point in
 * the pipeline, so nothing here is "reclaimable". [unpricedSeats] counts seats whose every
 * licence resolved to [PriceProvenance.UNPRICED]; those seats contribute nothing to
 * [monthlyCommitted] and are reported separately rather than folded in as zero-value lines.
 */
data class RosterResult(
    val seatCount: Int,
    val monthlyCommitted: Money,
    val unpricedSeats: Int,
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
        val seatIdByUser = seats.upsertAll(tenant.id, client.listUsers())

        val assignments = client.listLicenceAssignments()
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

        // Rule 8/§6: the tenant's plan governs whether a saving can be realised now, not any
        // per-licence fact -- see the batch's ruling on savings_line.realisable_now.
        results.saveSavingsLines(
            tenant.id, job.id, pricedLicences,
            realisableNow = tenant.planType != PlanType.ANNUAL_COMMITMENT,
        )

        // Only once every roster row above is committed does the job report itself ready --
        // a reader must never observe ROSTER_READY without the data behind it.
        jobs.markRosterReady(tenant.id, job.id)

        val monthlyCommitted = pricedLicences
            .mapNotNull { it.monthlyAmount }
            .fold(Money.zero(tenant.currency)) { total, amount -> total + amount }

        val unpricedSeats = pricedLicences
            .groupBy { it.seatId }
            .count { (_, licences) -> licences.all { it.provenance == PriceProvenance.UNPRICED } }

        return RosterResult(
            seatCount = seatIdByUser.size,
            monthlyCommitted = monthlyCommitted,
            unpricedSeats = unpricedSeats,
        )
    }
}

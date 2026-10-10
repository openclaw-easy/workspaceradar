package com.licencereclaim.insight

import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.hygiene.HygieneEngine
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.savings.SeatSavings
import org.springframework.stereotype.Component

/** Loads everything [BriefFactsBuilder] needs for one scan. All figures come from stored scan results. */
@Component
class BriefInputsLoader(
    private val results: ScanResultRepository,
    private val aiSeats: AiSeatRepository,
    private val hygiene: HygieneRepository,
    private val hygieneEngine: HygieneEngine,
    private val pricing: InsightPricing,
    private val calendar: BusinessCalendar,
) {
    fun load(tenant: Tenant, job: ScanJob): BriefInputs {
        val verdicts = results.verdicts(tenant.id, job.id)
        val lines = results.savingsLines(tenant.id, job.id).groupBy { it.seatId }
        val today = calendar.today()
        val atRiskIds = verdicts.filter {
            AtRiskProjector.project(it.state, it.confidence, it.lastActivityAt, it.thresholdDays, job.usageSnapshotDate, tenant.renewalDate, today)
                ?.beforeRenewal == true
        }.map { it.seatId }.toSet()
        val neverUsedSkus = results.neverUsedSeatSkus(tenant.id, job.id)
        val priced = pricing.licences(tenant, job.id, atRiskIds + neverUsedSkus.keys)
        return BriefInputs(
            currency = tenant.currency,
            planType = tenant.planType,
            renewalDate = tenant.renewalDate,
            scanPartial = job.status == ScanStatus.PARTIAL,
            seatSavings = verdicts.map { SeatSavings(it, lines[it.seatId].orEmpty()) },
            aiSeats = aiSeats.seats(tenant.id, job.id),
            // Only the never-used licences themselves: a licence still in its grace period is not waste.
            neverUsed = neverUsedSkus.map { (seatId, skus) -> priced[seatId].orEmpty().filter { it.skuId in skus } },
            atRiskBeforeRenewal = atRiskIds.map { priced[it].orEmpty() },
            // The security screen's own tally (suspended and archived accounts left out), so the
            // brief's count always equals the list it links to.
            adminsWithout2sv = hygieneEngine.summarise(hygiene.seats(tenant.id, job.id)).adminsTwoSvEnrolled.no,
            unpricedSeatCount = job.unpricedSeatCount ?: 0,
        )
    }
}

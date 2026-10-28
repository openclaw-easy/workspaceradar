package com.licencereclaim.agent

import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.config.BusinessCalendar
import com.licencereclaim.insight.AtRiskProjector
import com.licencereclaim.insight.InsightPricing
import com.licencereclaim.persistence.AiSeatRepository
import com.licencereclaim.persistence.ForwardingRepository
import com.licencereclaim.persistence.HygieneRepository
import com.licencereclaim.persistence.ScanJob
import com.licencereclaim.persistence.ScanJobRepository
import com.licencereclaim.persistence.ScanResultRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.persistence.Tenant
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.EditionFitState
import com.licencereclaim.scan.DomainLicenceService
import com.licencereclaim.scan.EditionFitService
import com.licencereclaim.scan.SharedMailboxService
import org.springframework.stereotype.Component

/**
 * Loads everything [FindingProducers] reads for one finished scan, from that scan's stored
 * results only (no Google call). At-risk ids are computed exactly as the brief's loader does.
 */
@Component
class FindingInputsLoader(
    private val results: ScanResultRepository,
    private val jobs: ScanJobRepository,
    private val seats: SeatRepository,
    private val aiSeats: AiSeatRepository,
    private val hygiene: HygieneRepository,
    private val forwarding: ForwardingRepository,
    private val sharedMailboxes: SharedMailboxService,
    private val editionFit: EditionFitService,
    private val domainLicences: DomainLicenceService,
    private val calendar: BusinessCalendar,
    private val pricing: InsightPricing,
) {
    fun load(tenant: Tenant, job: ScanJob): FindingInputs {
        val verdicts = results.verdicts(tenant.id, job.id)
        val lines = results.savingsLines(tenant.id, job.id)
        val today = calendar.today()
        val atRisk = verdicts.filter {
            AtRiskProjector.project(it.state, it.confidence, it.lastActivityAt, it.thresholdDays, job.usageSnapshotDate, tenant.renewalDate, today)
                ?.beforeRenewal == true
        }.map { it.seatId }.toSet()

        val neverUsed = results.neverUsedSeatSkus(tenant.id, job.id)
        val activePriced = pricing.licences(tenant, job.id, atRisk + neverUsed.keys).values.flatten()

        val hygieneFetched = hygiene.scan(tenant.id, job.id)?.fetched == true
        val hygieneSeats = if (hygieneFetched) hygiene.seats(tenant.id, job.id) else emptyList()

        val emailToSeat = seats.emails(tenant.id).entries.associate { it.value.lowercase() to it.key }
        val forwardingBySeat = if (forwarding.scan(tenant.id, job.id)?.fetched == true) {
            forwarding.rows(tenant.id, job.id)
                .mapNotNull { r -> emailToSeat[r.actorEmail.lowercase()]?.let { it to r.destinationDomain } }
                .toMap()
        } else emptyMap()

        val oversized = editionFit.assess(tenant, job.id)?.second
            ?.takeIf { it.state == EditionFitState.RECOMMENDED && it.current != null && it.target != null }
            ?.let { e ->
                val priced = e.monthlySavingMinor != null && e.provenance != null && e.provenance != PriceProvenance.UNPRICED
                EditionOversized(e.current!!.name, e.target!!.name, e.keptSeats, e.monthlySavingMinor.takeIf { priced }, e.provenance.takeIf { priced })
            }

        val unassigned = domainLicences.unassigned(tenant).let { u ->
            val figure = u.monthlyMinor
            UnassignedSummary(
                u.unassignedSeats, figure,
                figure?.let {
                    if (u.lines.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE }) PriceProvenance.LIST_PRICE_ESTIMATE
                    else PriceProvenance.ADMIN_DECLARED
                },
            )
        }

        val previous = jobs.finishedOldestFirst(tenant.id).filter { it.id != job.id }.lastOrNull()
        val previousVerdicts = previous?.let { results.verdicts(tenant.id, it.id) }
        val currentSeatIds = verdicts.map { it.seatId }.toSet()
        val previousSeatIds = previousVerdicts?.map { it.seatId }?.toSet()
        val departed = previousSeatIds.orEmpty() - currentSeatIds
        val released = if (previous == null || departed.isEmpty()) emptyMap() else {
            results.savingsLines(tenant.id, previous.id).filter { it.seatId in departed }.groupBy { it.seatId }.mapValues { (_, ls) ->
                val priced = ls.filter { it.monthlyAmount != null }
                if (priced.isEmpty()) SeatCost(null, null)
                else SeatCost(
                    priced.sumOf { it.monthlyAmount!!.minorUnits },
                    if (priced.any { it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE }) PriceProvenance.LIST_PRICE_ESTIMATE else PriceProvenance.ADMIN_DECLARED,
                )
            }
        }

        return FindingInputs(
            currency = tenant.currency,
            verdicts = verdicts,
            savingsLines = lines,
            activePricedLines = activePriced,
            neverUsedSeatSkus = neverUsed,
            atRiskBeforeRenewalSeatIds = atRisk,
            unusedAiAddons = aiSeats.seats(tenant.id, job.id).filter { it.verdict == AiSeatVerdict.NO_ACTIVITY_IN_APPS }
                .map { UnusedAiAddon(it.seatId, it.skuId, it.monthlyAmountMinor, it.provenance) },
            hygiene = hygieneSeats,
            hygieneFetched = hygieneFetched,
            forwardingBySeat = forwardingBySeat,
            sharedMailboxSeats = sharedMailboxes.find(tenant, job.id).candidates
                .map { SharedMailboxSeat(it.seatId, it.monthlyMinor, it.provenance) },
            editionOversized = oversized,
            unassigned = unassigned,
            currentSeatIds = currentSeatIds,
            previousSeatIds = previousSeatIds,
            releasedLicenceValueBySeat = released,
        )
    }
}

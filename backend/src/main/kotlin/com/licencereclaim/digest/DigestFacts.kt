package com.licencereclaim.digest

import com.licencereclaim.history.ChangeSet
import com.licencereclaim.money.Currency
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import com.licencereclaim.savings.SavingsSummary
import com.licencereclaim.config.BusinessCalendar
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** A priced group of licences: what they cost a month, how many are unpriced, and whether a
 *  list price fed the sum (the dashboard's dotted underline, the email's `*`). */
data class DigestAmount(val count: Int, val monthlyMinor: Long?, val unpricedCount: Int, val estimated: Boolean)

/**
 * What one digest email says, frozen when it is queued (`digest_outbox.facts`). Counts and
 * money only: no employee name or email is ever part of a digest (spec §1).
 */
data class DigestFacts(
    val jobId: UUID,
    val primaryDomain: String,
    val currency: Currency,
    val previousScanOn: LocalDate,
    val scanOn: LocalDate,
    /** Seats dormant in this scan that were not in the previous one; [DigestAmount.count] is seats. */
    val becameDormant: DigestAmount,
    /** Licences held on a dormant seat last time and gone now; [DigestAmount.count] is licences. */
    val released: DigestAmount,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val realisableNowMinor: Long?,
    val realisableAtRenewalMinor: Long?,
    /** A list price fed the current figure (the savings summary's list-price share is non-zero). */
    val figureEstimated: Boolean,
) {
    val anyEstimated: Boolean get() = becameDormant.estimated || released.estimated || figureEstimated
}

/** Builds [DigestFacts] from a change set and the new scan's savings summary. Pure. */
object DigestFactsBuilder {

    /** Null when there is nothing to tell: no seat became dormant and no licence was released,
     *  or the threshold changed (then [ChangeSet.becameDormant] is suppressed and a digest of
     *  releases alone would mislead about why seats moved). */
    /** [zone] dates the two scans as the admin's calendar does ([BusinessCalendar.zone]): a scan
     *  at 23:30 UTC ran on the next day in Berlin (audit 2026-10-10, finding 6). */
    fun build(
        change: ChangeSet,
        summary: SavingsSummary,
        primaryDomain: String,
        zone: ZoneId = BusinessCalendar.DEFAULT_ZONE,
    ): DigestFacts? {
        if (change.thresholdChanged) return null
        if (change.becameDormant.isEmpty() && change.released.isEmpty()) return null

        val dormantSeats = change.becameDormant.toSet()
        val dormantLines = change.to.costBySeatSku.filterKeys { (seat, _) -> seat in dormantSeats }.values
        val dormantPriced = dormantLines.mapNotNull { it.monthlyMinor }
        val releasedPriced = change.released.mapNotNull { it.monthlyMinor }
        val listPrice = summary.byProvenance[PriceProvenance.LIST_PRICE_ESTIMATE]

        return DigestFacts(
            jobId = change.to.jobId,
            primaryDomain = primaryDomain,
            currency = summary.currency,
            previousScanOn = change.from.startedAt.atZone(zone).toLocalDate(),
            scanOn = change.to.startedAt.atZone(zone).toLocalDate(),
            becameDormant = DigestAmount(
                count = dormantSeats.size,
                monthlyMinor = dormantPriced.takeIf { it.isNotEmpty() }?.sum(),
                unpricedCount = dormantLines.count { it.monthlyMinor == null },
                estimated = dormantLines.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE },
            ),
            released = DigestAmount(
                count = change.released.size,
                monthlyMinor = releasedPriced.takeIf { it.isNotEmpty() }?.sum(),
                unpricedCount = change.released.count { it.monthlyMinor == null },
                estimated = change.released.any { it.monthlyMinor != null && it.provenance == PriceProvenance.LIST_PRICE_ESTIMATE },
            ),
            planType = summary.planType,
            renewalDate = summary.renewalDate,
            realisableNowMinor = summary.realisableNow?.minorUnits,
            realisableAtRenewalMinor = summary.realisableAtRenewal?.minorUnits,
            figureEstimated = listPrice != null && listPrice.minorUnits > 0,
        )
    }
}

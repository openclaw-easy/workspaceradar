package com.licencereclaim.report

import com.licencereclaim.history.BankedSavings
import com.licencereclaim.money.Money
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.SavingsSummary
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** One dormant seat as the report's table shows it. */
data class ReportSeat(
    val primaryEmail: String,
    val orgUnitPath: String,
    val suspended: Boolean,
    val daysInactive: Int?,
    val neverUsed: Boolean,
    /** Google's own SKU names for this seat's licences, falling back to the SKU id. */
    val licenceNames: List<String>,
    /** The priced part of this seat's cost; null when none of its licences is priced. */
    val monthlyCost: Money?,
    val provenance: PriceProvenance?,
    /** Licences on this seat that are not in [monthlyCost] because no price resolved. */
    val unpricedSkuCount: Int,
)

/**
 * Everything the savings report shows, gathered in one place so that [ReportHtml] is a pure
 * function of it. Built only for a `COMPLETE` or `PARTIAL` scan: the report has no
 * "not yet computed" form.
 */
data class ReportFacts(
    val primaryDomain: String,
    val generatedOn: LocalDate,
    val jobId: UUID,
    val status: ScanStatus,
    val snapshotDate: LocalDate?,
    val pricedAt: Instant?,
    val thresholdDays: Int,
    /** The roster's committed monthly spend (`scan_job.committed_monthly_minor`). */
    val committedMonthly: Money?,
    /** Seats holding a licence we could not price, which [committedMonthly] therefore leaves out. */
    val unpricedSeatCount: Int = 0,
    val summary: SavingsSummary,
    val degradedVerdictCount: Int,
    val lastLoginMisleadingCount: Int,
    /** Dormant seats only, already in report order (most expensive first, then by email). */
    val seats: List<ReportSeat>,
    /** Licences released since the first kept scan, as money saved; null or empty when none. */
    val banked: BankedSavings? = null,
    /** The first kept COMPLETE scan's day: the "since" of [banked]. */
    val bankedSince: LocalDate? = null,
    /** Licences paid for but assigned to no one (feature 13); null or empty when none declared. */
    val unassigned: com.licencereclaim.savings.UnassignedSeats? = null,
    /** Whether the whole domain fits a cheaper edition (feature 15); null when not checked. */
    val editionFit: com.licencereclaim.savings.EditionFit? = null,
    /** Active seats that look like a shared role inbox (feature 16); null when not checked. */
    val sharedMailboxes: com.licencereclaim.savings.SharedMailboxes? = null,
)

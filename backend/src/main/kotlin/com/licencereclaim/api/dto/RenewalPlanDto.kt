package com.licencereclaim.api.dto

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.pricing.PriceProvenance
import java.time.LocalDate
import java.util.UUID

/** What the renewal view can show: [READY] carries a plan; every other value is a sentence. */
enum class RenewalViewState { PENDING, NOT_ANNUAL, NEEDS_RENEWAL_DATE, RENEWAL_PASSED, READY }

data class RenewalSeatDto(
    val seatId: UUID,
    val primaryEmail: String,
    val skuIds: List<String>,
    val monthlyAtRenewal: MoneyDto?,
    val provenance: PriceProvenance?,
    val unpricedLicenceCount: Int,
    val confidence: Confidence,
    val daysInactive: Int?,
    val suspended: Boolean,
    /**
     * Scheduled actions spec §5.5: the soonest date a waiting scheduled release of one of this seat's licences runs on (ruling
     * 635); null when none is scheduled. The CSV's `scheduled_for` says the same.
     */
    val scheduledFor: LocalDate? = null,
)

/** `GET /api/v1/scans/{id}/renewal-plan` -- docs/FEATURES.md, Batch 4 feature 3. */
data class RenewalPlanDto(
    val jobId: UUID,
    val status: ScanStatus,
    val state: RenewalViewState,
    val renewalDate: LocalDate?,
    val daysToRenewal: Long?,
    /** Identical to the savings envelope's `realisableAtRenewal` for the same scan. */
    val atRenewalTotal: MoneyDto?,
    val seats: List<RenewalSeatDto>,
    val listPriceOnAnnualPlan: Boolean,
    val atRiskBeforeRenewal: AtRiskGroupDto? = null,
)

/** Seats projected to go unused by the renewal date (AI insights spec §2.2). A projection:
 *  deliberately NOT part of [RenewalPlanDto.atRenewalTotal]. */
data class AtRiskGroupDto(
    val seatCount: Int,
    /** Sum of the group's priced licences; null when none has a price. */
    val monthlyTotal: MoneyDto?,
    /** Licences in the group with no price, left out of [monthlyTotal]. */
    val unpricedLicenceCount: Int,
    val seats: List<AtRiskSeatDto>,
    /** Rule 3: where [monthlyTotal]'s prices came from. [PriceProvenance.LIST_PRICE_ESTIMATE]
     *  when any priced licence in it is a list price (as the dormant total is marked estimated
     *  when any of its seats is), else [PriceProvenance.ADMIN_DECLARED]; null with no total. */
    val provenance: PriceProvenance? = null,
)

data class AtRiskSeatDto(val seatId: UUID, val primaryEmail: String, val projectedDormantOn: LocalDate, val monthly: MoneyDto?)

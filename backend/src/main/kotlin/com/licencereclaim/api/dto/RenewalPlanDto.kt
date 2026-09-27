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
    val monthlyTotal: MoneyDto?,
    val unpricedLicenceCount: Int,
    val seats: List<AtRiskSeatDto>,
)

data class AtRiskSeatDto(val seatId: UUID, val primaryEmail: String, val projectedDormantOn: LocalDate, val monthly: MoneyDto?)

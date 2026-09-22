package com.licencereclaim.api.dto

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.SeatRow
import com.licencereclaim.pricing.PriceProvenance
import java.time.Instant
import java.util.UUID

/** One row of `GET /api/v1/scans/{id}/seats`. [monthlyAmount] is present only when this seat's
 *  licences resolved to a single, priced reclaimable total (see
 *  [com.licencereclaim.persistence.ScanResultRepository.seatRows]'s KDoc for the mixed-provenance
 *  case) -- null for an ACTIVE/UNKNOWN seat, which has no `savings_line` row at all. */
data class SeatDto(
    val seatId: UUID,
    val primaryEmail: String,
    val orgUnitPath: String,
    val state: DormancyState,
    val confidence: Confidence,
    val suspended: Boolean,
    val daysInactive: Int?,
    val lastActivityAt: Instant?,
    val skuIds: List<String>,
    val monthlyAmount: MoneyDto?,
    val provenance: PriceProvenance?,
)

fun SeatRow.toDto(currency: Currency) = SeatDto(
    seatId = seatId,
    primaryEmail = primaryEmail,
    orgUnitPath = orgUnitPath,
    state = state,
    confidence = confidence,
    suspended = suspended,
    daysInactive = daysInactive,
    lastActivityAt = lastActivityAt,
    skuIds = skuIds,
    monthlyAmount = monthlyAmountMinor?.let { MoneyDto(it, currency) },
    provenance = provenance,
)

/** Paginated response envelope. [page] is 0-based; [totalCount] is the filtered count across
 *  every page, not just this one -- a client needs it to render "page X of Y" without a second
 *  round trip. */
data class SeatPageDto(
    val jobId: UUID,
    val page: Int,
    val size: Int,
    val totalCount: Int,
    val seats: List<SeatDto>,
)

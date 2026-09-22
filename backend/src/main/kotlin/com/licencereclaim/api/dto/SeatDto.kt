package com.licencereclaim.api.dto

import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.dormancy.DormancyState
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.SeatRow
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.PlanType
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * One row of `GET /api/v1/scans/{id}/seats`. [monthlyLicenceCost] is this seat's own resolved
 * licence cost -- present only when its licences resolved to a single, priced total (see
 * [com.licencereclaim.persistence.ScanResultRepository.seatRows]'s KDoc for the
 * mixed-provenance case); `null` for an ACTIVE/UNKNOWN seat, which has no `savings_line` row at
 * all.
 *
 * Deliberately **not** named or framed as a saving: it is a real, useful number on its own, but
 * whether it can actually be released this month depends on [SeatPageDto.planType], which lives
 * on the envelope, not this row -- calling it a saving here is exactly the unqualified promise
 * CLAUDE.md risk 1 warns against ("the UI must never promise savings that the customer's plan
 * cannot realise this month").
 */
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
    val monthlyLicenceCost: MoneyDto?,
    val provenance: PriceProvenance?,
    /** Item 10 of the batch-2 fix wave: how many of [skuIds] did NOT resolve to a price and
     *  so are excluded from [monthlyLicenceCost] -- see [SeatRow.unpricedSkuCount]'s own KDoc.
     *  A partly-priced seat must carry this signal itself; Batch 3 decides how to render it. */
    val unpricedSkuCount: Int,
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
    monthlyLicenceCost = monthlyAmountMinor?.let { MoneyDto(it, currency) },
    provenance = provenance,
    unpricedSkuCount = unpricedSkuCount,
)

/**
 * Paginated response envelope. Carries the same job-level qualifiers
 * [SavingsDto] does -- [status], [snapshotDate] and [degradedVerdictCount] -- so a client
 * cannot sum [SeatDto.monthlyLicenceCost] down a [com.licencereclaim.persistence.ScanStatus.PARTIAL]
 * page and render it as confidently as a
 * [com.licencereclaim.persistence.ScanStatus.COMPLETE] one (this endpoint had exactly that gap
 * before it carried these fields -- only a per-row `confidence` existed, with no job-level
 * signal a client summing the column would ever see).
 *
 * [planType] and [renewalDate] carry the same read-time plan context [SavingsDto] does (see its
 * KDoc), so a client can qualify [SeatDto.monthlyLicenceCost] the same way it qualifies
 * [SavingsDto.realisableNow]/[SavingsDto.realisableAtRenewal] -- an
 * [com.licencereclaim.savings.PlanType.ANNUAL_COMMITMENT] tenant's seat list must not be
 * rendered as a table of money the admin can release this month.
 *
 * [page] is 0-based; [totalCount] is the filtered count across every page, not just this one --
 * a client needs it to render "page X of Y" without a second round trip.
 */
data class SeatPageDto(
    val jobId: UUID,
    val status: ScanStatus,
    val snapshotDate: LocalDate?,
    val degradedVerdictCount: Int,
    val planType: PlanType,
    val renewalDate: LocalDate?,
    val page: Int,
    val size: Int,
    val totalCount: Int,
    val seats: List<SeatDto>,
)

/**
 * One row of `GET /api/v1/seats/{id}/signals` -- Rule 9's evidence drawer (Task 19). [sampled]
 * and [fetched] are deliberately two separate booleans, not one: a date the scan intended to
 * sample but never actually retrieved (a persistent 429/5xx dropped after retries -- see
 * [com.licencereclaim.scan.ReclamationCalculator.calculate]) must never render the same as a
 * date that was retrieved and genuinely showed no interaction. Collapsing them back into one
 * flag, or folding the distinction into [lastActiveAt] alone (e.g. treating both cases as
 * simply "null"), is exactly the mistake this type exists to prevent -- "absence of data is not
 * absence of activity" is the product's governing rule
 * ([com.licencereclaim.dormancy.DormancyEngine]'s own KDoc), and the API boundary is where a
 * client last has the chance to honour it.
 *
 * A row with `sampled = true, fetched = false` carries no real [signalKey] -- nothing was ever
 * retrieved for it -- so [signalKey] is a placeholder in that case
 * ([com.licencereclaim.api.SeatController]'s `NOT_FETCHED_SIGNAL_KEY`), kept non-null only so
 * this type never has to distinguish "no signal key" from "absent field" on the wire. A client
 * must key off [fetched], never [signalKey], to tell the two cases apart.
 */
data class SignalDto(
    val signalKey: String,
    val reportDate: LocalDate,
    val lastActiveAt: Instant?,
    val sampled: Boolean,
    val fetched: Boolean,
)

/**
 * `GET /api/v1/seats/{id}/signals` (Task 19) -- the full per-seat evidence trail behind one
 * verdict: every date the scan sampled, whether it was actually fetched, and what (if
 * anything) each fetched date showed for this seat. The verdict summary fields
 * ([state]/[confidence]/[daysInactive]/[lastActivityAt]/[determiningSignal]) mirror
 * [com.licencereclaim.dormancy.DormancyVerdict] so a client never has to reconcile this
 * response against a separately-fetched seat row to know what the verdict actually was.
 */
data class SeatSignalsDto(
    val seatId: UUID,
    val jobId: UUID,
    val primaryEmail: String,
    val state: DormancyState,
    val confidence: Confidence,
    val daysInactive: Int?,
    val lastActivityAt: Instant?,
    val determiningSignal: String?,
    val signals: List<SignalDto>,
)

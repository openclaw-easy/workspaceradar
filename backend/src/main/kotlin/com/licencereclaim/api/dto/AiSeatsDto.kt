package com.licencereclaim.api.dto

import com.licencereclaim.ai.AiSeatVerdict
import com.licencereclaim.ai.NotJudgedReason
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.pricing.PriceProvenance
import java.time.Instant
import java.util.UUID

/**
 * Whether there is an AI seat view to show, and if not, why. Four states, because the product
 * must never render "could not check" or "never checked" as "you have no AI seats":
 *
 *  - [PENDING]: the scan is still running.
 *  - [NOT_RECORDED]: the scan finished before this feature existed. A new scan will build it.
 *  - [UNAVAILABLE]: the AI add-on listing could not be read ([AiSeatsDto.unavailableReason]).
 *  - [READY]: the listing was read. There may still be zero AI seats -- that is then a fact.
 */
enum class AiViewState { PENDING, NOT_RECORDED, UNAVAILABLE, READY }

data class AiSeatDto(
    val seatId: UUID,
    val primaryEmail: String,
    val skuId: String,
    /** Google's own name for the add-on, e.g. "AI Expanded Access". */
    val skuName: String,
    val verdict: AiSeatVerdict,
    val notJudgedReason: NotJudgedReason?,
    /** Null when the activity log was not read: unknown, not zero. */
    val geminiEventCount: Int?,
    val lastGeminiActivityAt: Instant?,
    /** Null when unpriced -- AI add-ons have no published list price, so this is null unless the
     *  admin declared a rate for the SKU in Settings. Never a guess (Rule 3). */
    val monthlyCost: MoneyDto?,
    val provenance: PriceProvenance,
)

data class AiSeatsDto(
    val jobId: UUID,
    val status: ScanStatus,
    val state: AiViewState,
    val unavailableReason: String?,
    /** Null when there were no AI seats, so the log was never needed; false when it could not be
     *  read (e.g. `PERMISSION_DENIED` for a tenant who has not granted the new permission). */
    val activityFetched: Boolean?,
    val activityUnavailableReason: String?,
    val windowStart: Instant?,
    val windowEnd: Instant?,
    /** The window was shortened to data Google keeps, so a "no activity" verdict covers less
     *  time than the threshold asked for. */
    val windowDegraded: Boolean,
    val seatCount: Int,
    val inUseCount: Int,
    val noActivityCount: Int,
    val notJudgedCount: Int,
    /** Sum of the PRICED seats with no activity in apps; null when none of them is priced. */
    val noActivityMonthlyCost: MoneyDto?,
    val noActivityUnpricedCount: Int,
    val seats: List<AiSeatDto>,
)

package com.licencereclaim.api.dto

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.persistence.ScanStatus
import com.licencereclaim.persistence.ScanTrigger
import com.licencereclaim.pricing.PriceProvenance
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class HistoryScanDto(
    val jobId: UUID,
    val startedAt: Instant,
    val status: ScanStatus,
    val trigger: ScanTrigger,
    val thresholdDays: Int,
)

data class SeatRefDto(val seatId: UUID, val primaryEmail: String)

data class ReleasedLicenceDto(
    val seatId: UUID,
    val primaryEmail: String,
    val skuId: String,
    /** Google's product name for [skuId]; null if no kept scan recorded one. */
    val skuName: String? = null,
    /** What the licence cost at the scan that last saw it on a dormant seat. Null when unpriced. */
    val monthlyCost: MoneyDto?,
    val provenance: PriceProvenance,
    /** The start of the first scan that no longer saw it. */
    val releasedBy: Instant,
)

data class ChangeSetDto(
    val fromJobId: UUID,
    val toJobId: UUID,
    val fromStartedAt: Instant,
    val toStartedAt: Instant,
    val thresholdChanged: Boolean,
    val becameDormant: List<SeatRefDto>,
    val returnedToActivity: List<SeatRefDto>,
    val released: List<ReleasedLicenceDto>,
)

data class ReleasedSummaryDto(
    /** Start of the oldest kept finished scan: "since" in "released since …". Scans are kept 12
     *  months (RetentionScheduler), so this is not always when the domain connected. Null before any. */
    val since: Instant?,
    val count: Int,
    /** Sum of the priced releases; null when none is priced. */
    val monthlyValue: MoneyDto?,
    val unpricedCount: Int,
    /**
     * [monthlyValue] split by where each price came from (audit B5), as
     * [SavingsDto.byProvenance] does for savings: a total mixing declared and estimated prices
     * must be traceable to each (Rule 3). Only priced provenances appear; empty when none is.
     */
    val byProvenance: Map<PriceProvenance, MoneyDto>,
    val items: List<ReleasedLicenceDto>,
    /** The same releases as money saved, qualified by the declared plan ("savings banked"). */
    val banked: BankedSavingsDto,
)

/**
 * "Saved with WorkspaceRadar" (history/BankedSavingsCalculator.kt). [accruedToDate] is an estimate
 * (monthly cost prorated by day) and is null whenever it can't be stated honestly: nothing priced,
 * an undeclared plan, or an annual plan with no renewal date. On an annual plan a release only
 * counts from the renewal on or after it ([nextEffectiveOn] while one is still waiting).
 */
data class BankedSavingsDto(
    val realisation: BankedRealisation,
    val monthlyValue: MoneyDto?,
    val accruedToDate: MoneyDto?,
    val countingFrom: LocalDate?,
    val nextEffectiveOn: LocalDate?,
)

/** `GET /api/v1/history` -- docs/FEATURES.md, Batch 4 feature 2. */
data class HistoryDto(
    val monitoringEnabled: Boolean,
    val intervalDays: Long,
    /** When the weekly sweep will next rescan; null when monitoring is off or nothing has run. */
    val nextScanDueAfter: Instant?,
    val scans: List<HistoryScanDto>,
    /** Scans that finished with results, COMPLETE or PARTIAL: what the history compares. */
    val finishedScanCount: Int,
    /** Between the two most recent finished scans; null with fewer than two. */
    val latestChange: ChangeSetDto?,
    val released: ReleasedSummaryDto,
    /** Seats whose licence has gone unused since it was first seen (AI insights spec §2.3),
     *  from the latest finished scan; 0 when there is none yet. See
     *  [com.licencereclaim.persistence.ScanResultRepository.neverUsedSeatIds]. */
    val neverUsedLicenceCount: Int = 0,
    /** Whether change emails can be sent at all (`digest.enabled`); the switch is hidden when not. */
    val digestAvailable: Boolean = false,
    /** Where change emails go; null when they are off. */
    val digestRecipient: String? = null,
)

/** `PUT /api/v1/tenant/monitoring`. A one-property class is ambiguous to Jackson (it could be a
 *  bare `true`), so it is declared a properties creator: the body is `{"enabled": false}`. */
data class MonitoringUpdateRequestDto @JsonCreator(mode = JsonCreator.Mode.PROPERTIES) constructor(
    @param:JsonProperty("enabled") val enabled: Boolean,
)

/** `PUT /api/v1/tenant/digest`: `{"enabled": true}` sends change emails to the signed-in admin. */
data class DigestUpdateRequestDto @JsonCreator(mode = JsonCreator.Mode.PROPERTIES) constructor(
    @param:JsonProperty("enabled") val enabled: Boolean,
)

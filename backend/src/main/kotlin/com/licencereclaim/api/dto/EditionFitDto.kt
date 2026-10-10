package com.licencereclaim.api.dto

import com.licencereclaim.history.BankedRealisation
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.savings.BusinessEdition
import com.licencereclaim.savings.EditionCaveat
import java.time.LocalDate
import java.util.UUID

/**
 * `GET /api/v1/scans/{id}/edition-fit` (feature 15): is the whole domain on a bigger Business
 * edition than it needs? `state` PENDING while the scan runs, NOT_RECORDED for a scan from before
 * the check; otherwise the engine's verdict. Unknown storage or Vault is NOT_JUDGED, never a fit.
 */
data class EditionFitDto(
    val jobId: UUID,
    val state: String,
    val reason: String?,
    val current: BusinessEdition?,
    val target: BusinessEdition?,
    val seats: Int,
    /** The seats [monthlySaving] is over: [seats] less the idle and shared-mailbox seats already
     *  counted in full in their own figures, so the figures never count a seat twice. */
    val keptSeats: Int,
    val usedMb: Long?,
    val targetPoolMb: Long?,
    val storageReportDate: LocalDate?,
    val vaultUsed: Boolean?,
    val monthlySaving: MoneyDto?,
    val provenance: PriceProvenance?,
    val realisation: BankedRealisation,
    val renewalDate: LocalDate?,
    val caveats: List<EditionCaveat>,
)

package com.licencereclaim.api.dto

import com.licencereclaim.google.ReadState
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
    /** Spec 2026-11-20 §6: what Home's storage line says; null while the scan runs. */
    val storagePressure: StoragePressureDto? = null,
)

/**
 * Spec 2026-11-20 §6: Google's count of users by how much of their storage quota they used, and the domain's pool. Not a
 * finding and no figure. [bandsState] null: the scan recorded no customer report (it ran before the read, or the stage
 * failed). A band is null when Google left it out and every band is null unless [bandsState] is READ: unknown, never 0.
 * [usedMb] and [poolMb] are both set or both null: the pool is the one Business edition's per-user pool times its seats
 * ([com.licencereclaim.agent.StorageCheck.pool]), never Google's `total_quota_in_mb`.
 */
data class StoragePressureDto(
    val bandsState: ReadState?,
    val bandsReportDate: LocalDate?,
    val usersQuotaLt50: Int?,
    val usersQuota50To80: Int?,
    val usersQuotaGe80: Int?,
    val usedMb: Long?,
    val poolMb: Long?,
)

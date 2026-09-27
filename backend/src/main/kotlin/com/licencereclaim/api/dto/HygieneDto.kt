package com.licencereclaim.api.dto

import com.licencereclaim.hygiene.HygieneSummary
import com.licencereclaim.hygiene.PasswordStrength
import com.licencereclaim.persistence.ScanStatus
import java.time.LocalDate
import java.util.UUID

/** Same four states as the AI view, for the same reason: "could not check" and "never checked"
 *  must never render as a clean bill of health. */
enum class HygieneViewState { PENDING, NOT_RECORDED, UNAVAILABLE, READY }

/** One seat's facts. Every null is unknown -- not reported by Google -- never "fine". */
data class SeatHygieneDto(
    val seatId: UUID,
    val primaryEmail: String,
    val inReport: Boolean,
    val twoSvEnrolled: Boolean?,
    val twoSvEnforced: Boolean?,
    val adminRoles: Int?,
    val authorizedApps: Int?,
    val passwordStrength: PasswordStrength?,
    /** Google's label verbatim, for a value we do not interpret. */
    val passwordStrengthRaw: String?,
    val passwordLengthCompliant: Boolean?,
    val lessSecureAppsAllowed: Boolean?,
    /** Cannot sign in, so shown but left out of the summary's tallies (audit B7). */
    val suspended: Boolean,
    val archived: Boolean,
)

/** `GET /api/v1/scans/{id}/hygiene` -- docs/FEATURES.md, Batch 4 feature 4. */
data class HygieneDto(
    val jobId: UUID,
    val status: ScanStatus,
    val state: HygieneViewState,
    val unavailableReason: String?,
    val reportDate: LocalDate?,
    val summary: HygieneSummary?,
    val seats: List<SeatHygieneDto>,
)

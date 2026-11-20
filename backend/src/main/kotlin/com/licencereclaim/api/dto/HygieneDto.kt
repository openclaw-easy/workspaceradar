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
    /** The report's role count; null when Google left it out, even for a known admin. */
    val adminRoles: Int?,
    /** Holds an admin role: the Directory's answer, else [adminRoles] > 0, else unknown (null). */
    val admin: Boolean?,
    val authorizedApps: Int?,
    val passwordStrength: PasswordStrength?,
    /** Google's label verbatim, for a value we do not interpret. */
    val passwordStrengthRaw: String?,
    val passwordLengthCompliant: Boolean?,
    val lessSecureAppsAllowed: Boolean?,
    /** Cannot sign in, so shown but left out of the summary's tallies (audit B7). */
    val suspended: Boolean,
    val archived: Boolean,
    /**
     * Settings audit spec §2: the account's admin roles as described ("Help Desk Admin for /Sales, until 4 December 2026"), only
     * when the security reads are on and the roles were read on this scan; null otherwise, never "no role". Only adds: [admin]
     * stays the Directory's answer (ruling 391). An empty list on an account the Directory flags as an admin means no role
     * assigned to the account itself was read (it may hold one through a group), never that it holds none.
     */
    val roleNames: List<String>? = null,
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
    /** Mail forwarded outside the domain (feature 14), with its own state: it is a separate read. */
    val forwarding: ForwardingViewDto? = null,
)

/**
 * Who turned on forwarding of their mail to an outside address in the window (login audit log).
 * UNAVAILABLE means the log could not be read -- never "nobody forwards". Only the destination's
 * domain is held, never the outside address.
 */
data class ForwardingViewDto(
    val state: HygieneViewState,
    val unavailableReason: String?,
    val windowStart: java.time.Instant?,
    val windowEnd: java.time.Instant?,
    val events: List<ForwardingEventDto>,
)

data class ForwardingEventDto(
    val primaryEmail: String,
    val destinationDomain: String,
    val turnedOnAt: java.time.Instant,
)

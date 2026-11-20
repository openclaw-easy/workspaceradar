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
    /** Spec 2026-11-20 §1.1: Google accepted the strength keys on this report; false or null, every protection is unknown. */
    val strengthRead: Boolean? = null,
    /** Spec §1.4, §2.2: the admin-account read, its own state (a separate stage). */
    val adminAccounts: AdminAccountsViewDto? = null,
    /** One row per active seat holding an admin role (the Directory's flag), names people as People does. Empty unless [state] is READY. */
    val admins: List<AdminAccountDto> = emptyList(),
    /** Spec §3.3: the primary domain's public mail DNS on this scan. */
    val mailDns: MailDnsDto? = null,
    /** Spec §7: Google's list of third-party apps with access to users' data. */
    val apps: AuthorizedAppsDto = AuthorizedAppsDto.pending(),
)

/** Spec 2026-11-20 §1.4, ruling 453: how an admin account's sign-in is protected, from Google's account report. */
enum class SignInProtection {
    /** A passkey or security key is enrolled (either count above zero); enrolled, not used. */
    KEY,
    /** 2-step verification on, no passkey or key enrolled. */
    TWO_SV_NO_KEY,
    /** Google says 2-step verification does not protect it. */
    NOT_PROTECTED,
    UNKNOWN,
}

/** The admin-account stage on this scan. [adminsOverCap]/[superAdminsOverCap]: accounts not asked, so unknown, never "not set". */
data class AdminAccountsViewDto(
    val state: HygieneViewState,
    val unavailableReason: String?,
    val adminsOverCap: Int,
    val superAdminsOverCap: Int,
)

/**
 * One admin account (spec §1.4, §2.2). [signInState] null: not asked (over the cap, or the stage did not run), shown as "Could
 * not check". [phoneCodeAt]: the latest sign-in Google logged with a code sent to a phone. Recovery is presence only and read for
 * super admins only: [recoveryState] null on any other admin. Every null is unknown, never "none".
 */
data class AdminAccountDto(
    val seatId: UUID,
    val primaryEmail: String,
    val superAdmin: Boolean?,
    val protection: SignInProtection,
    val twoSvProtected: Boolean?,
    val passkeysEnrolled: Int?,
    val securityKeys: Int?,
    val signInState: com.licencereclaim.google.SignInState?,
    val signInMethods: List<String>,
    val phoneCodeAt: java.time.Instant?,
    val recoveryState: com.licencereclaim.google.RecoveryState?,
    val recoveryEmailSet: Boolean?,
    val recoveryPhoneSet: Boolean?,
)

/**
 * Spec §3.3: one look at the primary domain's public MX, SPF, DMARC and DKIM. A status is null when the look did not run
 * ([state] UNAVAILABLE); UNKNOWN is a query with no definite answer. The records are as kept (each cut to 512 characters).
 */
data class MailDnsDto(
    val state: HygieneViewState,
    val unavailableReason: String?,
    val domain: String?,
    val checkedAt: java.time.Instant?,
    val mx: com.licencereclaim.dns.MxStatus?,
    val spf: com.licencereclaim.dns.SpfStatus?,
    val dmarc: com.licencereclaim.dns.DmarcStatus?,
    val dmarcPolicy: String?,
    val dmarcFoundAt: String?,
    val dkim: com.licencereclaim.dns.DkimStatus?,
    val mxHosts: List<String>,
    val spfRecords: List<String>,
    val dmarcRecords: List<String>,
    /** The definite failures, in the review's order; empty is "none found", never "all fine" while a status is UNKNOWN. */
    val gaps: List<com.licencereclaim.dns.MailDnsGap>,
    /** The records were too long to keep (`MailDnsStage`'s last resort): the statuses and gaps stand, the records are not shown. */
    val omitted: Boolean = false,
)

/**
 * Spec §7: [state] READY with [readState] READ (a list) or NONE_LISTED (Google lists none); UNAVAILABLE with UNREAD,
 * NOT_READABLE or UNREADABLE (an odd shape: unknown, never "no apps"). [truncated]: Google listed more than the 500 kept.
 */
data class AuthorizedAppsDto(
    val state: HygieneViewState,
    val readState: com.licencereclaim.google.AppsState?,
    val unavailableReason: String?,
    val reportDate: LocalDate?,
    val truncated: Boolean,
    val apps: List<AuthorizedAppDto>,
) {
    companion object {
        fun pending() = AuthorizedAppsDto(HygieneViewState.PENDING, null, null, null, false, emptyList())
    }
}

/** An app Google lists, with how many users granted it access; never who. A null name is one Google gives no name for. */
data class AuthorizedAppDto(val name: String?, val users: Int)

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

package com.licencereclaim.hygiene

import com.licencereclaim.google.UsageReport
import java.util.UUID

/**
 * Google's own password-strength label, when we recognise it. Google's documentation lists the
 * parameter as a string without enumerating its values, so only these two are interpreted.
 * Anything else is kept verbatim in [SeatHygiene.passwordStrengthRaw] and counted as unknown.
 */
enum class PasswordStrength { STRONG, WEAK }

/**
 * One seat's account hygiene facts on the report date. Every field is nullable, and null means
 * **unknown**: Google did not report it, or reported something we do not recognise. Unknown is
 * never folded into either side of a count (docs/FEATURES.md, Batch 4 feature 4).
 */
data class SeatHygiene(
    val seatId: UUID,
    /** The seat appears in the usage report at all. False means every fact below is unknown. */
    val inReport: Boolean,
    val twoSvEnrolled: Boolean?,
    val twoSvEnforced: Boolean?,
    val adminRoles: Int?,
    val authorizedApps: Int?,
    val passwordStrength: PasswordStrength?,
    val passwordStrengthRaw: String?,
    val passwordLengthCompliant: Boolean?,
    val passwordLengthComplianceRaw: String?,
    val lessSecureAppsAllowed: Boolean?,
    /** Suspended or archived accounts cannot sign in, so they are shown but never tallied (B7). */
    val suspended: Boolean = false,
    val archived: Boolean = false,
    /**
     * Holds an admin role. The Directory's own answer when it gave one ([com.licencereclaim.google.GoogleUser.isAdmin],
     * read live at the scan), else [adminRoles] > 0 from the report, else unknown. The report's role
     * count alone went missing on the first live scan (2026-10-13), hiding the domain's super admin.
     */
    val admin: Boolean? = adminRoles?.let { it > 0 },
    /** The Directory's `isAdmin` flag alone ([com.licencereclaim.google.GoogleUser.isSuperAdmin]), whether or not the report lists the seat; null is unknown. */
    val superAdmin: Boolean? = null,
    /** The Directory's last sign-in, kept only for a super admin; null otherwise, and when Google has no date. Never read as "never". */
    val lastSignInAt: java.time.Instant? = null,
    /** Spec 2026-11-20 §1.1: `accounts:is_2sv_protected`, read only when Google accepts the strength keys; null is unknown. */
    val twoSvProtected: Boolean? = null,
    /** `accounts:num_passkeys_enrolled`: enrolled, not used (ruling 405); null is unknown, never zero. */
    val passkeysEnrolled: Int? = null,
    /** `accounts:num_security_keys`: enrolled, not used; null is unknown, never zero. */
    val securityKeys: Int? = null,
)

/** A yes/no fact across seats: how many are yes, how many no, and how many we could not tell. */
data class Tally(val yes: Int, val no: Int, val unknown: Int)

data class HygieneSummary(
    /** Active accounts only: every tally below is over these. */
    val seatCount: Int,
    val twoSvEnrolled: Tally,
    val twoSvEnforced: Tally,
    /** Seats holding an admin role ([SeatHygiene.admin]); unknown when neither source said. */
    val admins: Tally,
    /** Among seats known to hold an admin role: enrolled in 2SV or not. */
    val adminsTwoSvEnrolled: Tally,
    val strongPassword: Tally,
    val passwordLengthCompliant: Tally,
    val lessSecureAppsAllowed: Tally,
    /** Seats known to have authorised at least one third-party app, and the total authorisations. */
    val seatsWithAuthorizedApps: Tally,
    val totalAuthorizedApps: Int,
    /** Left out of every tally above (audit B7); an account both suspended and archived is archived. */
    val suspendedCount: Int,
    val archivedCount: Int,
)

/** Pure. Reads the Accounts usage report into per-seat facts and totals. */
class HygieneEngine {

    fun judge(
        tenantId: UUID,
        seatIdFor: (UUID, String) -> UUID,
        seatIds: Collection<UUID>,
        report: UsageReport,
        suspended: Set<UUID> = emptySet(),
        archived: Set<UUID> = emptySet(),
        /** The Directory's admin status per seat, where Google gave one. */
        directoryAdmin: Map<UUID, Boolean> = emptyMap(),
        /** The Directory's `isAdmin` flag per seat, where Google gave one. */
        directorySuperAdmin: Map<UUID, Boolean> = emptyMap(),
        /** The Directory's last sign-in per seat: only a super admin's is kept. */
        directoryLastSignIn: Map<UUID, java.time.Instant> = emptyMap(),
    ): List<SeatHygiene> {
        val rowsBySeat = report.rows.associateBy { seatIdFor(tenantId, it.userId) }
        return seatIds.sorted().map { seatId ->
            val p = rowsBySeat[seatId]?.parameters
            val facts = if (p == null) {
                SeatHygiene(seatId, false, null, null, null, null, null, null, null, null, null)
            } else {
                val strengthRaw = p[PASSWORD_STRENGTH]
                val lengthRaw = p[PASSWORD_LENGTH_COMPLIANCE]
                SeatHygiene(
                    seatId = seatId,
                    inReport = true,
                    twoSvEnrolled = bool(p[TWO_SV_ENROLLED]),
                    twoSvEnforced = bool(p[TWO_SV_ENFORCED]),
                    adminRoles = count(p[ADMIN_ROLES]),
                    authorizedApps = count(p[AUTHORIZED_APPS]),
                    passwordStrength = PasswordStrength.entries.firstOrNull { it.name == strengthRaw?.trim()?.uppercase() },
                    passwordStrengthRaw = strengthRaw,
                    passwordLengthCompliant = when (lengthRaw?.trim()?.uppercase()) {
                        "COMPLIANT" -> true
                        "NON_COMPLIANT" -> false
                        else -> null
                    },
                    passwordLengthComplianceRaw = lengthRaw,
                    lessSecureAppsAllowed = bool(p[LESS_SECURE_APPS]),
                    // Spec 2026-11-20 §1.1: present only when the report asked for them; a missing value is unknown.
                    twoSvProtected = bool(p[TWO_SV_PROTECTED]),
                    passkeysEnrolled = count(p[PASSKEYS_ENROLLED]),
                    securityKeys = count(p[SECURITY_KEYS]),
                )
            }
            facts.copy(
                suspended = seatId in suspended,
                archived = seatId in archived,
                admin = directoryAdmin[seatId] ?: facts.admin,
                superAdmin = directorySuperAdmin[seatId],
                lastSignInAt = directoryLastSignIn[seatId].takeIf { directorySuperAdmin[seatId] == true },
            )
        }
    }

    fun summarise(all: List<SeatHygiene>): HygieneSummary {
        val seats = active(all)
        fun tally(f: (SeatHygiene) -> Boolean?) =
            Tally(seats.count { f(it) == true }, seats.count { f(it) == false }, seats.count { f(it) == null })
        val knownAdmins = seats.filter { it.admin == true }
        return HygieneSummary(
            seatCount = seats.size,
            twoSvEnrolled = tally { it.twoSvEnrolled },
            twoSvEnforced = tally { it.twoSvEnforced },
            admins = tally { it.admin },
            adminsTwoSvEnrolled = Tally(
                knownAdmins.count { it.twoSvEnrolled == true },
                knownAdmins.count { it.twoSvEnrolled == false },
                knownAdmins.count { it.twoSvEnrolled == null },
            ),
            strongPassword = tally { s -> s.passwordStrength?.let { it == PasswordStrength.STRONG } },
            passwordLengthCompliant = tally { it.passwordLengthCompliant },
            lessSecureAppsAllowed = tally { it.lessSecureAppsAllowed },
            seatsWithAuthorizedApps = tally { s -> s.authorizedApps?.let { it > 0 } },
            totalAuthorizedApps = seats.sumOf { it.authorizedApps ?: 0 },
            suspendedCount = all.count { it.suspended && !it.archived },
            archivedCount = all.count { it.archived },
        )
    }

    private fun bool(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    private fun count(raw: String?): Int? = raw?.trim()?.toIntOrNull()?.takeIf { it >= 0 }

    companion object {
        /** Ruling 289: who the tallies count: suspended or archived accounts cannot sign in (audit B7). Ask Radar reads the same. */
        fun active(all: List<SeatHygiene>): List<SeatHygiene> = all.filter { !it.suspended && !it.archived }

        const val TWO_SV_ENROLLED = "accounts:is_2sv_enrolled"
        const val TWO_SV_ENFORCED = "accounts:is_2sv_enforced"
        const val ADMIN_ROLES = "accounts:num_roles_assigned"
        const val AUTHORIZED_APPS = "accounts:num_authorized_apps"
        const val PASSWORD_STRENGTH = "accounts:password_strength"
        const val PASSWORD_LENGTH_COMPLIANCE = "accounts:password_length_compliance"
        const val LESS_SECURE_APPS = "accounts:is_less_secure_apps_access_allowed"

        /** Names confirmed against Google's Accounts parameter reference on 2026-09-25. All sit
         *  under `admin.reports.usage.readonly`, which the product already holds: no new scope. */
        val PARAMETERS = listOf(
            TWO_SV_ENROLLED, TWO_SV_ENFORCED, ADMIN_ROLES, AUTHORIZED_APPS,
            PASSWORD_STRENGTH, PASSWORD_LENGTH_COMPLIANCE, LESS_SECURE_APPS,
        )

        const val TWO_SV_PROTECTED = "accounts:is_2sv_protected"
        const val PASSKEYS_ENROLLED = "accounts:num_passkeys_enrolled"
        const val SECURITY_KEYS = "accounts:num_security_keys"

        /**
         * Spec 2026-11-20 §1.1: optional, asked only when Google accepts them ([com.licencereclaim.google.OptionalSignalGuard.probeNames]),
         * since one name Google refuses fails the whole report with a 400. Same scope, `admin.reports.usage.readonly`.
         */
        val STRENGTH_PARAMETERS = listOf(TWO_SV_PROTECTED, PASSKEYS_ENROLLED, SECURITY_KEYS)
    }
}

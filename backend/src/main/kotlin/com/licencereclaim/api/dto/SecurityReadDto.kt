package com.licencereclaim.api.dto

import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.security.AssigneeKind
import com.licencereclaim.security.Verdict
import com.licencereclaim.security.VerdictSource
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Settings audit spec §1.7: what Security shows of the settings. Hidden is a 404 (the gate is off for the tenant); the rest
 * carry the spec's sentence in [SettingsAuditDto.message]. Never a state that reads "fine" from something not read.
 */
enum class SettingsAuditState { OFFER, WAITING, READ, PARTIAL, REFUSED, FAILED, NO_OU_ACCESS }

/**
 * One unit's row of a check: only units holding an active seat; the empty ones are counted in [SettingCheckDto.emptyUnits].
 * [activeUsers] places the scan's active seats by their org unit path as the Directory gives it today (the only place a
 * user's unit is kept), so an older scan's counts follow people who have since moved.
 */
data class SettingRowDto(
    val path: String,
    val activeUsers: Int,
    val verdict: Verdict,
    val source: VerdictSource,
    /** The whitelisted reduced values (ruling 378): booleans, enum names, a date, counts. */
    val facts: Map<String, Any>,
    val exceptions: Int,
    val riskyExceptions: Int,
    /** Risky only through a group, licence or other partial rule ("for some people there"). */
    val viaException: Boolean,
    val unknownReason: String?,
)

data class SettingCheckDto(
    val id: SettingCheckId,
    val name: String,
    val consoleUrl: String,
    /** False: one of the check's types was not read on this scan; [unreadMessage] says so, and [rows] is empty. */
    val read: Boolean,
    val unreadMessage: String?,
    val rows: List<SettingRowDto>,
    val emptyUnits: Int,
    /** The open REVIEW of the check's finding, if any. */
    val proposalId: UUID?,
)

/** "Radar was not allowed to see {settings / org units / admin roles}." for each read scope the grant lacks. */
data class MissingScopeDto(val scope: String, val sentence: String)

/** `GET /api/v1/security/settings`. */
data class SettingsAuditDto(
    val state: SettingsAuditState,
    val message: String?,
    val jobId: UUID?,
    /** The scan's start ("From the scan of {date}"). */
    val scanStartedAt: Instant?,
    val checks: List<SettingCheckDto>,
    val missingScopes: List<MissingScopeDto>,
    /** `/oauth2/grant?feature=SECURITY_READ&return=…` when a grant would add something, or the org units must be granted again. */
    val grantUrl: String?,
)

/**
 * `OFFER`: no read scope held (the settings section's offer asks for all three); `NOT_ALLOWED`: the read grant was made without
 * the roles scope (a partial grant, ruling 564), so the list says that, never the offer.
 */
enum class RolesState { OFFER, NOT_ALLOWED, WAITING, READ, REFUSED, FAILED }

data class RoleAssignmentDto(
    val roleName: String,
    /** Null when `roles.list` did not name the role. */
    val superAdmin: Boolean?,
    val assigneeKind: AssigneeKind,
    /** The seat's address; "a group" or "an account Radar has no record of" otherwise (rulings 379, 394). */
    val assignee: String,
    val seatId: UUID?,
    /** The unit's path, "an organisational unit" when the scan did not read it; null for the whole domain. */
    val scopePath: String?,
    val conditional: Boolean,
    val expiresOn: LocalDate?,
    /** The whole assignment in words ("Help Desk Admin for /Sales, until 4 December 2026"). */
    val description: String,
)

/** `GET /api/v1/security/roles`: every assignment, groups and unmatched accounts included (spec §2). */
data class RolesDto(
    val state: RolesState,
    val message: String?,
    val jobId: UUID?,
    val assignments: List<RoleAssignmentDto>,
    /** Distinct groups holding a role on this scan (ruling 540); no group is named. */
    val groupCount: Int,
    val grantUrl: String?,
)

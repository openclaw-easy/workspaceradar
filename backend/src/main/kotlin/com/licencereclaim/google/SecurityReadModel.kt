package com.licencereclaim.google

import java.math.BigDecimal
import java.time.Instant

/**
 * Settings audit spec (2026-11-20) §1.2: one Cloud Identity policy as Radar reads it. [settingType] is without the
 * `settings/` prefix Google writes (live fact, 2026-11-20); [orgUnitId] is compared after [PolicySettings.normaliseOrgUnitId];
 * [group] is null when Google sends it empty; [value]'s keys are snake_case at every level (ruling 377), its values JSON's
 * own: Boolean, String, [BigDecimal], List, Map. [sortOrder] is null when Google sent none Radar can read.
 */
data class SettingPolicy(
    val name: String?,
    val settingType: String,
    val origin: String?,
    val orgUnitId: String?,
    val group: String?,
    val query: String?,
    val sortOrder: BigDecimal?,
    val value: Map<String, Any?>,
)

enum class PolicyTypeRead { READ, NOT_READABLE, UNREAD }

/**
 * The Policy API as one scan read it, one setting type at a time (ruling 372). A type [PolicyTypeRead.NOT_READABLE] (400 or
 * 404 on its first page) or [PolicyTypeRead.UNREAD] (refused, failed, out of time, too many pages, not understood) is unknown
 * on this read, never "nothing set", and none of its policies is here.
 */
data class PolicyListing(
    val policies: List<SettingPolicy>,
    val readByType: Map<String, PolicyTypeRead>,
    val reasonByType: Map<String, String> = emptyMap(),
) {
    val readTypes: Set<String> get() = readByType.filterValues { it == PolicyTypeRead.READ }.keys
    val unreadTypes: Set<String> get() = readByType.filterValues { it == PolicyTypeRead.UNREAD }.keys
    val notReadableTypes: Set<String> get() = readByType.filterValues { it == PolicyTypeRead.NOT_READABLE }.keys

    companion object {
        fun unavailable(types: Collection<String>, reason: String) =
            PolicyListing(emptyList(), types.associateWith { PolicyTypeRead.UNREAD }, types.associateWith { reason })
    }
}

/** One organisational unit: [id] normalised ([PolicySettings.normaliseOrgUnitId]), [parentId] null for the root only. */
data class OrgUnit(val id: String, val path: String, val parentId: String?)

/** `orgunits.list` as one scan read it. [fetched] false: unknown, and [reason] says why (`PERMISSION_DENIED`, ...). */
data class OrgUnitListing(val fetched: Boolean, val units: List<OrgUnit>, val reason: String? = null) {
    companion object {
        fun unavailable(reason: String) = OrgUnitListing(false, emptyList(), reason)
    }
}

/** A role as `roles.list` names it: never its privileges or description (ruling 395). Flags null when Google sent none. */
data class AdminRole(val roleId: String, val roleName: String?, val systemRole: Boolean?, val superAdminRole: Boolean?)

/**
 * One role assignment: [assignedTo] is a user id, a group id or a service account's id, told apart by [assigneeType]
 * (`USER`, `GROUP`; null when Google sent none). [scopeType] `CUSTOMER` or `ORG_UNIT`; [orgUnitId] normalised.
 * [conditional]: Google sent a `condition`. [expiresAt]: `expirationDetails.expireTime`.
 */
data class AdminRoleAssignment(
    val assignmentId: String,
    val roleId: String,
    val assignedTo: String,
    val assigneeType: String?,
    val scopeType: String?,
    val orgUnitId: String?,
    val conditional: Boolean,
    val expiresAt: Instant?,
)

/** `roles.list` and `roleAssignments.list` as one scan read them: both whole, or [fetched] false with a [reason]. */
data class RoleListing(
    val fetched: Boolean,
    val roles: List<AdminRole>,
    val assignments: List<AdminRoleAssignment>,
    val reason: String? = null,
) {
    companion object {
        fun unavailable(reason: String) = RoleListing(false, emptyList(), emptyList(), reason)
    }
}

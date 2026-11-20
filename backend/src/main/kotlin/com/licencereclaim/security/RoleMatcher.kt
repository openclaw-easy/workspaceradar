package com.licencereclaim.security

import com.licencereclaim.google.AdminRole
import com.licencereclaim.google.RoleListing
import java.time.Instant
import java.util.UUID

/** Who holds an assignment, as far as Radar can tell (ruling 394): a seat, a group (members unknown), or nobody it knows. */
enum class AssigneeKind { SEAT, GROUP, UNMATCHED }

/**
 * One role assignment as stored (spec §1.6, `role_assignment_seen`). [roleName] is the display name (ruling 392).
 * [superAdminRole] and [systemRole] are null when `roles.list` did not name the role. [scopeOrgUnitId] null is the whole
 * domain; [RoleMatcher.UNKNOWN_UNIT] an org-unit scope Google named no unit for.
 */
data class RoleAssignmentRow(
    val assignmentId: String,
    val roleName: String,
    val superAdminRole: Boolean?,
    val systemRole: Boolean?,
    val assigneeKind: AssigneeKind,
    val seatId: UUID?,
    val scopeOrgUnitId: String?,
    val conditional: Boolean,
    val expiresAt: Instant?,
    /**
     * For a [AssigneeKind.GROUP] assignment only: which of this scan's distinct groups holds it (1, 2, ...), so groups can be
     * counted (ruling 540). Numbered in Google's order within one scan; never the group's id or anything derived from it.
     */
    val groupOrdinal: Int? = null,
)

/**
 * Settings audit spec §2, pure: role assignments matched to seats. Roles add information and never remove it (ruling 391):
 * nothing here makes a seat the Directory calls an admin a non-admin.
 */
object RoleMatcher {
    /** A role `roles.list` did not name: shown as a role, never guessed. */
    const val UNKNOWN_ROLE = "An admin role"

    /** An org-unit scope without a unit id: never shown as the whole domain. */
    const val UNKNOWN_UNIT = "unknown"

    const val MAX_ROLE_NAME = 100

    /** Ruling 392: Google's system role names, as the Admin console shows them. Anything else is shown as Google gives it. */
    val SYSTEM_NAMES: Map<String, String> = mapOf(
        "_SEED_ADMIN_ROLE" to "Super Admin",
        "_GROUPS_ADMIN_ROLE" to "Groups Admin",
        "_GROUPS_EDITOR_ROLE" to "Groups Editor",
        "_GROUPS_READER_ROLE" to "Groups Reader",
        "_USER_MANAGEMENT_ADMIN_ROLE" to "User Management Admin",
        "_HELP_DESK_ADMIN_ROLE" to "Help Desk Admin",
        "_SERVICES_ADMIN_ROLE" to "Services Admin",
        "_MOBILE_ADMIN_ROLE" to "Mobile Admin",
        "_STORAGE_ADMIN_ROLE" to "Storage Admin",
    )

    fun displayName(role: AdminRole?): String {
        val raw = role?.roleName?.trim()?.takeIf { it.isNotEmpty() } ?: return UNKNOWN_ROLE
        return (SYSTEM_NAMES[raw] ?: raw).take(MAX_ROLE_NAME)
    }

    fun match(listing: RoleListing, seatByGoogleId: Map<String, UUID>): List<RoleAssignmentRow> {
        if (!listing.fetched) return emptyList()
        val roles = listing.roles.associateBy { it.roleId }
        // Ruling 540: one number per distinct group within this scan; an assignment naming no group counts as its own.
        val ordinals = mutableMapOf<String, Int>()
        var next = 0
        return listing.assignments.map { a ->
            val role = roles[a.roleId]
            val seat = if (a.assigneeType == "GROUP") null else seatByGoogleId[a.assignedTo]
            val kind = when {
                a.assigneeType == "GROUP" -> AssigneeKind.GROUP
                seat != null -> AssigneeKind.SEAT
                else -> AssigneeKind.UNMATCHED
            }
            RoleAssignmentRow(
                assignmentId = a.assignmentId,
                roleName = displayName(role),
                superAdminRole = role?.superAdminRole ?: role?.let { it.roleName == "_SEED_ADMIN_ROLE" }.takeIf { it == true },
                systemRole = role?.systemRole ?: role?.let { r -> r.roleName in SYSTEM_NAMES }.takeIf { it == true },
                assigneeKind = kind,
                seatId = seat,
                scopeOrgUnitId = if (a.scopeType == "ORG_UNIT") a.orgUnitId ?: UNKNOWN_UNIT else null,
                conditional = a.conditional,
                expiresAt = a.expiresAt,
                groupOrdinal = if (kind != AssigneeKind.GROUP) null
                else a.assignedTo.trim().takeIf { it.isNotEmpty() }?.let { ordinals.getOrPut(it) { ++next } } ?: ++next,
            )
        }
    }

    /** The scope's path for display; null for the whole domain or a unit the tree does not hold ("an organisational unit"). */
    fun scopePath(row: RoleAssignmentRow, tree: OrgUnitTree?): String? = row.scopeOrgUnitId?.let { tree?.unit(it)?.path }
}

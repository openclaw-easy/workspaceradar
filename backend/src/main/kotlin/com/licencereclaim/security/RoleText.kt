package com.licencereclaim.security

import com.licencereclaim.savings.SavingsLabels
import java.time.ZoneId
import java.util.UUID

/**
 * Settings audit spec §2, pure: how one role assignment reads wherever it is shown ("Super Admin", "Help Desk Admin for
 * /Sales, until 4 December 2026"). The scope is the unit's path when the scan read it, else "an organisational unit"; never
 * the whole domain for a unit scope (ruling 527). Group and unmatched assignees are never named (rulings 379, 394).
 */
object RoleText {
    const val SOME_UNIT = "an organisational unit"
    const val GROUP = "a group"
    const val UNMATCHED = "an account Radar has no record of"

    /** The unit's path for [row]'s scope, by unit id; null for the whole domain. */
    fun scopePath(row: RoleAssignmentRow, pathByUnit: Map<String, String>): String? =
        row.scopeOrgUnitId?.let { pathByUnit[it] ?: SOME_UNIT }

    fun describe(row: RoleAssignmentRow, pathByUnit: Map<String, String>, zone: ZoneId): String = buildString {
        append(row.roleName)
        scopePath(row, pathByUnit)?.let { append(" for ").append(it) }
        if (row.conditional) append(", with a condition")
        row.expiresAt?.let { append(", until ").append(it.atZone(zone).toLocalDate().format(SavingsLabels.longDate)) }
    }

    /** Each seat's described roles, in a stable order (super admin role first, then by name). */
    fun bySeat(rows: List<RoleAssignmentRow>, pathByUnit: Map<String, String>, zone: ZoneId): Map<UUID, List<String>> =
        rows.filter { it.assigneeKind == AssigneeKind.SEAT && it.seatId != null }
            .sortedWith(compareBy<RoleAssignmentRow> { if (it.superAdminRole == true) 0 else 1 }.thenBy { it.roleName }.thenBy { it.assignmentId })
            .groupBy({ it.seatId!! }, { describe(it, pathByUnit, zone) })
            .mapValues { (_, names) -> names.distinct() }

    /** The assignments held by a group: whoever is in it is an admin, and Radar cannot see who (ruling 393). */
    fun groupAssignments(rows: List<RoleAssignmentRow>): List<RoleAssignmentRow> = rows.filter { it.assigneeKind == AssigneeKind.GROUP }

    /** How many distinct groups hold a role on this scan (ruling 540); a group row without an ordinal counts as its own. */
    fun groupCount(rows: List<RoleAssignmentRow>): Int {
        val groups = groupAssignments(rows)
        return groups.mapNotNull { it.groupOrdinal }.toSet().size + groups.count { it.groupOrdinal == null }
    }
}

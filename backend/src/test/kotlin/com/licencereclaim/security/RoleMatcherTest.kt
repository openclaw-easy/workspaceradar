package com.licencereclaim.security

import com.licencereclaim.google.AdminRole
import com.licencereclaim.google.AdminRoleAssignment
import com.licencereclaim.google.OrgUnit
import com.licencereclaim.google.RoleListing
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/** Settings audit spec §2, rulings 391-395: who holds which admin role, matched to seats and never guessed. */
class RoleMatcherTest {
    private val admin = UUID.randomUUID()
    private val carol = UUID.randomUUID()
    private val seats = mapOf("u-admin" to admin, "u-carol" to carol)
    private val tree = OrgUnitTree(listOf(OrgUnit("root", "/", null), OrgUnit("sales", "/Sales", "root")))
    private val until = Instant.parse("2026-12-04T00:00:00Z")

    private val roles = listOf(
        AdminRole("1", "_SEED_ADMIN_ROLE", systemRole = true, superAdminRole = true),
        AdminRole("2", "_HELP_DESK_ADMIN_ROLE", systemRole = true, superAdminRole = false),
        AdminRole("3", "_USER_MANAGEMENT_ADMIN_ROLE", systemRole = true, superAdminRole = false),
        AdminRole("4", "Billing helpers " + "x".repeat(200), systemRole = false, superAdminRole = false),
        AdminRole("5", "_SOME_NEW_ROLE", systemRole = true, superAdminRole = false),
    )

    private fun assignment(id: String, role: String, to: String, type: String? = "USER", scope: String? = "CUSTOMER", ou: String? = null, conditional: Boolean = false, expires: Instant? = null) =
        AdminRoleAssignment(id, role, to, type, scope, ou, conditional, expires)

    private val listing = RoleListing(
        true, roles,
        listOf(
            assignment("a1", "1", "u-admin"),
            assignment("a2", "2", "u-carol", scope = "ORG_UNIT", ou = "sales", expires = until),
            assignment("a3", "3", "g-helpdesk", type = "GROUP"),
            assignment("a4", "4", "u-gone", conditional = true),
            assignment("a5", "5", "u-admin", scope = "ORG_UNIT", ou = "nowhere"),
            assignment("a6", "99", "u-carol"),
        ),
    )

    @Test
    fun `matches users to seats, keeps groups as groups and an id with no seat as unmatched`() {
        val rows = RoleMatcher.match(listing, seats).associateBy { it.assignmentId }
        assertThat(rows["a1"]!!.assigneeKind to rows["a1"]!!.seatId).isEqualTo(AssigneeKind.SEAT to admin)
        assertThat(rows["a1"]!!.roleName).isEqualTo("Super Admin")
        assertThat(rows["a1"]!!.superAdminRole).isTrue()
        assertThat(rows["a3"]!!.assigneeKind to rows["a3"]!!.seatId).isEqualTo(AssigneeKind.GROUP to null)
        assertThat(rows["a4"]!!.assigneeKind).describedAs("a service account or a deleted user: never guessed").isEqualTo(AssigneeKind.UNMATCHED)
        assertThat(rows["a4"]!!.conditional).isTrue()
    }

    @Test
    fun `groups are numbered within the scan, one number per group and none for anyone else, never their id (ruling 540)`() {
        val groups = RoleListing(
            true, roles,
            listOf(
                assignment("g1", "3", "g-b", type = "GROUP"), assignment("g2", "2", "g-a", type = "GROUP"), assignment("g3", "2", "g-b", type = "GROUP"),
                assignment("g4", "2", " ", type = "GROUP"), assignment("u1", "1", "u-admin"),
            ),
        )
        val rows = RoleMatcher.match(groups, seats).associateBy { it.assignmentId }
        assertThat(listOf("g1", "g2", "g3", "g4", "u1").map { rows[it]!!.groupOrdinal }).containsExactly(1, 2, 1, 3, null)
        assertThat(RoleText.groupCount(rows.values.toList())).describedAs("a group named by nobody counts as its own").isEqualTo(3)
        assertThat(rows.values.map { it.toString() }).noneMatch { "g-a" in it || "g-b" in it }
    }

    @Test
    fun `names system roles from the fixed table, custom ones as given cut to 100, and an unknown system name raw`() {
        val rows = RoleMatcher.match(listing, seats).associateBy { it.assignmentId }
        assertThat(rows["a2"]!!.roleName).isEqualTo("Help Desk Admin")
        assertThat(rows["a3"]!!.roleName).isEqualTo("User Management Admin")
        assertThat(rows["a4"]!!.roleName).hasSize(100).startsWith("Billing helpers ")
        assertThat(rows["a4"]!!.systemRole).isFalse()
        assertThat(rows["a5"]!!.roleName).isEqualTo("_SOME_NEW_ROLE")
        assertThat(rows["a6"]!!.roleName).describedAs("a role roles.list did not name").isEqualTo(RoleMatcher.UNKNOWN_ROLE)
        assertThat(rows["a6"]!!.superAdminRole).isNull()
    }

    @Test
    fun `an org unit scope is kept by id and shown by path, the whole domain as no unit, and an unknown unit never as the domain`() {
        val rows = RoleMatcher.match(listing, seats).associateBy { it.assignmentId }
        assertThat(rows["a1"]!!.scopeOrgUnitId).isNull()
        assertThat(rows["a2"]!!.scopeOrgUnitId).isEqualTo("sales")
        assertThat(rows["a2"]!!.expiresAt).isEqualTo(until)
        assertThat(RoleMatcher.scopePath(rows["a2"]!!, tree)).isEqualTo("/Sales")
        assertThat(RoleMatcher.scopePath(rows["a5"]!!, tree)).isNull()
        assertThat(rows["a5"]!!.scopeOrgUnitId).isEqualTo("nowhere")
        val noId = RoleMatcher.match(RoleListing(true, roles, listOf(assignment("b1", "2", "u-carol", scope = "ORG_UNIT", ou = null))), seats).single()
        assertThat(noId.scopeOrgUnitId).describedAs("an org-unit scope Google named no unit for is not the whole domain").isEqualTo(RoleMatcher.UNKNOWN_UNIT)
    }

    @Test
    fun `a listing that was not read matches nothing`() {
        assertThat(RoleMatcher.match(RoleListing.unavailable("PERMISSION_DENIED"), seats)).isEmpty()
    }
}

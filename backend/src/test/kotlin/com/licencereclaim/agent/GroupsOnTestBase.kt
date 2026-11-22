package com.licencereclaim.agent

import com.licencereclaim.persistence.GroupAuditRow
import com.licencereclaim.persistence.GroupsReadStatus
import org.springframework.test.context.TestPropertySource
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * The agent on with `GROUPS_AUDIT_ENABLED` on: every Spring test that needs the groups gate on shares this one context. Rows are
 * written straight into V52's tables for a finished scan, as the stage would have written them.
 */
@TestPropertySource(properties = ["licencereclaim.groups-audit.enabled=true"])
abstract class GroupsOnTestBase : AgentTestBase() {

    protected fun seedGroups(
        tenantId: UUID, job: UUID, rows: List<GroupAuditRow>,
        list: GroupsReadStatus = GroupsReadStatus.READ, settings: GroupsReadStatus = GroupsReadStatus.READ, members: GroupsReadStatus = GroupsReadStatus.READ,
        listed: Int = rows.size, complete: Boolean = true, reason: String? = null, absent: Set<String> = emptySet(),
    ) {
        jdbc.sql("delete from groups_audit_group where tenant_id = ? and scan_job_id = ?").params(tenantId, job).update()
        jdbc.sql("delete from groups_audit_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, job).update()
        jdbc.sql(
            """insert into groups_audit_scan (scan_job_id, tenant_id, list_status, settings_status, members_status, reason, groups_listed,
                                              list_complete, groups_examined, settings_read, members_read, members_partial, read_at, absent_groups)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::text[])""",
        ).params(
            job, tenantId, list.name, settings.name, members.name, reason, listed, complete, rows.size, rows.count { it.settingsRead },
            rows.count { it.membersRead == com.licencereclaim.google.GroupPartRead.READ }, rows.count { it.membersRead == com.licencereclaim.google.GroupPartRead.PARTIAL },
            Timestamp.from(Instant.parse("2026-11-21T08:00:00Z")), absent.toTypedArray(),
        ).update()
        rows.forEach { r ->
            jdbc.sql(
                """insert into groups_audit_group (tenant_id, scan_job_id, group_email, group_name, direct_members, settings_read, who_can_join,
                                                   who_can_view_group, who_can_view_membership, who_can_post, allow_external, members_read,
                                                   members_seen, owners, leaver_owners, outside_members, outside_domains, more_outside_domains, leaver_seat_ids)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::text[], ?, ?::uuid[])""",
            ).params(
                tenantId, job, r.email, r.name, r.directMembers, r.settingsRead, r.whoCanJoin, r.whoCanViewGroup, r.whoCanViewMembership,
                r.whoCanPost, r.allowExternal, r.membersRead.name, r.membersSeen, r.owners, r.leaverOwners, r.outsideMembers,
                r.outsideDomains.toTypedArray(), r.moreOutsideDomains, r.leaverSeatIds.map { it.toString() }.toTypedArray(),
            ).update()
        }
    }

    /** Open to the internet the conservative way (ruling 981): anyone can join, and the group allows outside members. */
    protected fun openGroup(email: String = "open@fixture.example") = GroupAuditRow(
        email, "Open", 3, settingsRead = true, whoCanJoin = "ANYONE_CAN_JOIN", whoCanViewGroup = "ALL_MEMBERS_CAN_VIEW",
        whoCanViewMembership = "ALL_MEMBERS_CAN_VIEW", whoCanPost = "ALL_MEMBERS_CAN_POST", allowExternal = true,
        membersRead = com.licencereclaim.google.GroupPartRead.READ, membersSeen = 3, owners = 1,
    )

    protected fun outsideGroup(email: String = "partners@fixture.example") = openGroup(email).copy(
        whoCanJoin = "INVITED_CAN_JOIN", allowExternal = true, outsideMembers = 2, outsideDomains = listOf("partner.test"),
    )

    protected fun leaverGroup(email: String, leaver: UUID) = openGroup(email).copy(
        whoCanJoin = "INVITED_CAN_JOIN", owners = 1, leaverOwners = 1, leaverSeatIds = listOf(leaver),
    )
}

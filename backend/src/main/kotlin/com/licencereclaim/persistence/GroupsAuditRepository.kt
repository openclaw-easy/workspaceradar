package com.licencereclaim.persistence

import com.licencereclaim.google.GroupPartRead
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/** Groups audit spec §3.1: how much of one part of the groups read one scan saw. */
enum class GroupsReadStatus { READ, PARTIAL, NOT_GRANTED, NOT_ENABLED, PERMISSION_DENIED, FAILED }

/**
 * Spec §3.1, one `groups_audit_scan` row. [listStatus] the group list; [settingsStatus] and [membersStatus] what was read of the
 * [groupsExamined] groups (the first 200 by address, ruling 953). [reason]: codes only.
 */
data class GroupsAuditScanRecord(
    val listStatus: GroupsReadStatus,
    val settingsStatus: GroupsReadStatus,
    val membersStatus: GroupsReadStatus,
    val reason: String?,
    val groupsListed: Int,
    val listComplete: Boolean,
    val groupsExamined: Int,
    val settingsRead: Int,
    val membersRead: Int,
    val membersPartial: Int,
    val readAt: Instant,
    /** Ruling 994: addresses an open groups finding named that this scan's complete list no longer has. */
    val absentGroups: Set<String> = emptySet(),
) {
    /** Every listed group was examined: the list ended and nothing was left past the cap. */
    val everyGroupExamined: Boolean get() = listComplete && groupsExamined == groupsListed

    /** Ruling 963: a kind can be resolved ("no group is open any more") only from a read that saw every group's part. */
    val settingsComplete: Boolean get() = everyGroupExamined && settingsStatus == GroupsReadStatus.READ
    val membersComplete: Boolean get() = everyGroupExamined && membersStatus == GroupsReadStatus.READ
}

/**
 * Spec §3.1, one `groups_audit_group` row: what one scan read of one group. Settings values are null unless [settingsRead] (and
 * each is null when Google sent an unknown value). Counts are of the members read ([membersRead]). [outsideDomains]: at most five,
 * the most members first; [leaverSeatIds]: suspended or archived seats among the direct members (ruling 961).
 */
data class GroupAuditRow(
    val email: String,
    val name: String?,
    val directMembers: Int?,
    val settingsRead: Boolean,
    val whoCanJoin: String? = null,
    val whoCanViewGroup: String? = null,
    val whoCanViewMembership: String? = null,
    val whoCanPost: String? = null,
    val allowExternal: Boolean? = null,
    val membersRead: GroupPartRead = GroupPartRead.UNREAD,
    val membersSeen: Int = 0,
    val owners: Int = 0,
    val leaverOwners: Int = 0,
    val outsideMembers: Int = 0,
    val outsideDomains: List<String> = emptyList(),
    val moreOutsideDomains: Int = 0,
    val leaverSeatIds: List<UUID> = emptyList(),
)

@Repository
class GroupsAuditRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /** The scan row and its group rows, replacing the job's earlier ones; only while the job is in flight, under its row lock. */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: GroupsAuditScanRecord, groups: List<GroupAuditRow>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        deleteRows(jdbc, tenantId, jobId)
        val rows = groups.map(::clean).filter { it.email.length in 3..320 && it.email.indexOf('@') > 0 }.distinctBy { it.email }
        val examined = maxOf(scan.groupsExamined, rows.size)
        jdbc.sql(
            """insert into groups_audit_scan (scan_job_id, tenant_id, list_status, settings_status, members_status, reason, groups_listed,
                                              list_complete, groups_examined, settings_read, members_read, members_partial, read_at, absent_groups)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::text[])""",
        ).params(
            jobId, tenantId, scan.listStatus.name, scan.settingsStatus.name, scan.membersStatus.name, scan.reason?.take(MAX_REASON),
            maxOf(scan.groupsListed, examined), scan.listComplete, examined,
            scan.settingsRead.coerceIn(0, examined), scan.membersRead.coerceIn(0, examined),
            scan.membersPartial.coerceIn(0, examined - scan.membersRead.coerceIn(0, examined)), Timestamp.from(scan.readAt),
            scan.absentGroups.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().sorted().take(MAX_ABSENT).toTypedArray(),
        ).update()
        if (rows.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into groups_audit_group (tenant_id, scan_job_id, group_email, group_name, direct_members, settings_read, who_can_join,
                                               who_can_view_group, who_can_view_membership, who_can_post, allow_external, members_read,
                                               members_seen, owners, leaver_owners, outside_members, outside_domains, more_outside_domains,
                                               leaver_seat_ids)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::text[], ?, ?::uuid[])""",
            rows.map { r ->
                arrayOf<Any?>(
                    tenantId, jobId, r.email, r.name, r.directMembers, r.settingsRead, r.whoCanJoin, r.whoCanViewGroup,
                    r.whoCanViewMembership, r.whoCanPost, r.allowExternal, r.membersRead.name, r.membersSeen, r.owners, r.leaverOwners,
                    r.outsideMembers, r.outsideDomains.toTypedArray(), r.moreOutsideDomains, r.leaverSeatIds.map { it.toString() }.toTypedArray(),
                )
            },
        )
    }

    fun scan(tenantId: UUID, jobId: UUID): GroupsAuditScanRecord? =
        jdbc.sql(
            """select list_status, settings_status, members_status, reason, groups_listed, list_complete, groups_examined, settings_read,
                      members_read, members_partial, read_at, absent_groups
               from groups_audit_scan where tenant_id = ? and scan_job_id = ?""",
        ).params(tenantId, jobId).query { rs, _ ->
            GroupsAuditScanRecord(
                status(rs.getString("list_status")), status(rs.getString("settings_status")), status(rs.getString("members_status")),
                rs.getString("reason"), rs.getInt("groups_listed"), rs.getBoolean("list_complete"), rs.getInt("groups_examined"),
                rs.getInt("settings_read"), rs.getInt("members_read"), rs.getInt("members_partial"), rs.getTimestamp("read_at").toInstant(),
                texts(rs, "absent_groups").toSet(),
            )
        }.optional().orElse(null)

    /**
     * Ruling 1150 (final review M-3, ruling 933 carried over): whether the tenant's latest finished scan was told by Google that the token
     * may not read the groups, their settings or their members (any part `PERMISSION_DENIED`). Then a grant starts a scan at once.
     */
    fun latestReadDenied(tenantId: UUID): Boolean =
        jdbc.sql(
            """select 'PERMISSION_DENIED' in (s.list_status, s.settings_status, s.members_status) from scan_job j
               left join groups_audit_scan s on s.tenant_id = j.tenant_id and s.scan_job_id = j.id
               where j.tenant_id = ? and j.status in ('COMPLETE', 'PARTIAL') order by j.started_at desc limit 1""",
        ).params(tenantId).query { rs, _ -> rs.getBoolean(1) }.optional().orElse(false)

    /** The scan's group rows, by address. */
    fun groups(tenantId: UUID, jobId: UUID): List<GroupAuditRow> =
        jdbc.sql(
            """select group_email, group_name, direct_members, settings_read, who_can_join, who_can_view_group, who_can_view_membership,
                      who_can_post, allow_external, members_read, members_seen, owners, leaver_owners, outside_members, outside_domains,
                      more_outside_domains, leaver_seat_ids
               from groups_audit_group where tenant_id = ? and scan_job_id = ? order by group_email""",
        ).params(tenantId, jobId).query { rs, _ ->
            GroupAuditRow(
                email = rs.getString("group_email"), name = rs.getString("group_name"),
                directMembers = rs.getInt("direct_members").takeUnless { rs.wasNull() },
                settingsRead = rs.getBoolean("settings_read"),
                whoCanJoin = rs.getString("who_can_join"), whoCanViewGroup = rs.getString("who_can_view_group"),
                whoCanViewMembership = rs.getString("who_can_view_membership"), whoCanPost = rs.getString("who_can_post"),
                allowExternal = rs.getBoolean("allow_external").takeUnless { rs.wasNull() },
                membersRead = runCatching { GroupPartRead.valueOf(rs.getString("members_read")) }.getOrDefault(GroupPartRead.UNREAD),
                membersSeen = rs.getInt("members_seen"), owners = rs.getInt("owners"), leaverOwners = rs.getInt("leaver_owners"),
                outsideMembers = rs.getInt("outside_members"), outsideDomains = texts(rs, "outside_domains"),
                moreOutsideDomains = rs.getInt("more_outside_domains"), leaverSeatIds = uuids(rs, "leaver_seat_ids"),
            )
        }.list()

    /** A row as the table accepts it: counts in range, five domains at most, a name of the allowed length. */
    private fun clean(r: GroupAuditRow): GroupAuditRow {
        val seen = r.membersSeen.coerceAtLeast(0)
        val owners = r.owners.coerceIn(0, seen)
        val domains = r.outsideDomains.distinct().take(MAX_DOMAINS)
        return r.copy(
            email = r.email.trim().lowercase(),
            name = r.name?.trim()?.take(MAX_NAME)?.takeIf { it.isNotEmpty() },
            directMembers = r.directMembers?.takeIf { it >= 0 },
            whoCanJoin = r.whoCanJoin.takeIf { r.settingsRead }, whoCanViewGroup = r.whoCanViewGroup.takeIf { r.settingsRead },
            whoCanViewMembership = r.whoCanViewMembership.takeIf { r.settingsRead }, whoCanPost = r.whoCanPost.takeIf { r.settingsRead },
            allowExternal = r.allowExternal.takeIf { r.settingsRead },
            membersSeen = seen, owners = owners, leaverOwners = r.leaverOwners.coerceIn(0, owners),
            outsideMembers = r.outsideMembers.coerceIn(0, seen), outsideDomains = domains,
            moreOutsideDomains = r.moreOutsideDomains.coerceAtLeast(0) + (r.outsideDomains.distinct().size - domains.size),
            leaverSeatIds = r.leaverSeatIds.distinct(),
        )
    }

    private fun status(raw: String?): GroupsReadStatus = runCatching { GroupsReadStatus.valueOf(raw!!) }.getOrDefault(GroupsReadStatus.FAILED)

    private fun texts(rs: ResultSet, column: String): List<String> =
        (rs.getArray(column)?.array as? Array<*>)?.map { it as String }.orEmpty()

    private fun uuids(rs: ResultSet, column: String): List<UUID> =
        (rs.getArray(column)?.array as? Array<*>)?.map { it as? UUID ?: UUID.fromString(it.toString()) }.orEmpty()

    companion object {
        const val MAX_REASON = 120
        const val MAX_NAME = 120
        const val MAX_DOMAINS = 5
        const val MAX_ABSENT = 500

        /** The two tables, children first: what [ScanResultRepository.deleteResults] clears for a failed scan. */
        val TABLES = listOf("groups_audit_group", "groups_audit_scan")

        fun deleteRows(jdbc: JdbcClient, tenantId: UUID, jobId: UUID) {
            TABLES.forEach { table -> jdbc.sql("delete from $table where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update() }
        }
    }
}

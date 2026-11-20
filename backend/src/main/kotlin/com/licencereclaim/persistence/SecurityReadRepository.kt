package com.licencereclaim.persistence

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.OrgUnit
import com.licencereclaim.google.SettingCheckId
import com.licencereclaim.security.AssigneeKind
import com.licencereclaim.security.OuVerdict
import com.licencereclaim.security.RoleAssignmentRow
import com.licencereclaim.security.Verdict
import com.licencereclaim.security.VerdictSource
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** What one part of the security reads came to on a scan (spec §1.6). */
enum class SecurityReadStatus { READ, PARTIAL, NOT_GRANTED, NOT_ENABLED, PERMISSION_DENIED, FAILED }

/** Spec §1.6, `security_read_scan`: what one scan's security reads could see. [orgUnits] and [roles] are never PARTIAL. */
data class SecurityReadScanRecord(
    val orgUnits: SecurityReadStatus,
    val settings: SecurityReadStatus,
    val roles: SecurityReadStatus,
    val readTypes: Set<String>,
    val unreadTypes: Set<String>,
    val notReadableTypes: Set<String>,
    val readAt: Instant,
)

/** Everything one scan stored of the security reads. */
data class SecurityReadView(
    val scan: SecurityReadScanRecord,
    val orgUnits: List<OrgUnit>,
    val verdicts: List<OuVerdict>,
    val roles: List<RoleAssignmentRow>,
)

/** The roles part of one scan's reads: [rows] mean something only when [status] is READ. [pathByUnit]: the scoped units' paths. */
data class SecurityRolesRead(val status: SecurityReadStatus, val rows: List<RoleAssignmentRow>, val pathByUnit: Map<String, String>) {
    val read: Boolean get() = status == SecurityReadStatus.READ
}

@Repository
class SecurityReadRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate, private val mapper: ObjectMapper) {

    /** The scan row and its rows, replacing the job's earlier ones; only while the job is in flight, under its row lock. */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, record: SecurityReadScanRecord, orgUnits: List<OrgUnit>, verdicts: List<OuVerdict>, roles: List<RoleAssignmentRow>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        delete(tenantId, jobId)
        jdbc.sql(
            """insert into security_read_scan (scan_job_id, tenant_id, org_units, settings, roles, read_types, unread_types, not_readable_types, read_at)
               values (?, ?, ?, ?, ?, ?::text[], ?::text[], ?::text[], ?)""",
        ).params(
            jobId, tenantId, record.orgUnits.name, record.settings.name, record.roles.name,
            record.readTypes.sorted().toTypedArray(), record.unreadTypes.sorted().toTypedArray(), record.notReadableTypes.sorted().toTypedArray(),
            Timestamp.from(record.readAt),
        ).update()
        val units = orgUnits.distinctBy { it.id }
        if (units.isNotEmpty()) {
            jdbcTemplate.batchUpdate(
                "insert into org_unit_seen (tenant_id, scan_job_id, org_unit_id, path, parent_id) values (?, ?, ?, ?, ?)",
                units.map { arrayOf<Any?>(tenantId, jobId, it.id, it.path.take(MAX_PATH), it.parentId) },
            )
        }
        val rows = verdicts.distinctBy { it.check to it.orgUnitId }
        if (rows.isNotEmpty()) {
            jdbcTemplate.batchUpdate(
                """insert into setting_verdict (tenant_id, scan_job_id, check_id, org_unit_id, verdict, source, facts, exceptions, risky_exceptions, unknown_reason)
                   values (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)""",
                rows.map {
                    arrayOf<Any?>(
                        tenantId, jobId, it.check.name, it.orgUnitId, it.verdict.name, it.source.name, mapper.writeValueAsString(it.facts),
                        it.exceptions, it.riskyExceptions, it.unknownReason,
                    )
                },
            )
        }
        val assignments = roles.distinctBy { it.assignmentId }
        if (assignments.isNotEmpty()) {
            jdbcTemplate.batchUpdate(
                """insert into role_assignment_seen (tenant_id, scan_job_id, assignment_id, role_name, super_admin_role, system_role, assignee_kind,
                                                     seat_id, scope_org_unit_id, conditional, expires_at, group_ordinal)
                   values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                assignments.map {
                    arrayOf<Any?>(
                        tenantId, jobId, it.assignmentId, it.roleName.take(MAX_ROLE_NAME), it.superAdminRole, it.systemRole, it.assigneeKind.name,
                        it.seatId, it.scopeOrgUnitId, it.conditional, it.expiresAt?.let(Timestamp::from), it.groupOrdinal,
                    )
                },
            )
        }
    }

    fun forScan(tenantId: UUID, jobId: UUID): SecurityReadView? {
        val scan = jdbc.sql(
            """select org_units, settings, roles, read_types, unread_types, not_readable_types, read_at
               from security_read_scan where tenant_id = ? and scan_job_id = ?""",
        ).params(tenantId, jobId).query { rs, _ ->
            SecurityReadScanRecord(
                SecurityReadStatus.valueOf(rs.getString("org_units")), SecurityReadStatus.valueOf(rs.getString("settings")),
                SecurityReadStatus.valueOf(rs.getString("roles")), texts(rs, "read_types"), texts(rs, "unread_types"),
                texts(rs, "not_readable_types"), rs.getTimestamp("read_at").toInstant(),
            )
        }.optional().orElse(null) ?: return null
        val units = jdbc.sql("select org_unit_id, path, parent_id from org_unit_seen where tenant_id = ? and scan_job_id = ? order by path")
            .params(tenantId, jobId).query { rs, _ -> OrgUnit(rs.getString("org_unit_id"), rs.getString("path"), rs.getString("parent_id")) }.list()
        val verdicts = jdbc.sql(
            """select check_id, org_unit_id, verdict, source, facts, exceptions, risky_exceptions, unknown_reason
               from setting_verdict where tenant_id = ? and scan_job_id = ? order by check_id, org_unit_id""",
        ).params(tenantId, jobId).query { rs, _ ->
            @Suppress("UNCHECKED_CAST")
            val facts = mapper.readValue(rs.getString("facts"), Map::class.java) as Map<String, Any>
            OuVerdict(
                SettingCheckId.valueOf(rs.getString("check_id")), rs.getString("org_unit_id"), Verdict.valueOf(rs.getString("verdict")),
                VerdictSource.valueOf(rs.getString("source")), facts, rs.getInt("exceptions"), rs.getInt("risky_exceptions"), rs.getString("unknown_reason"),
            )
        }.list()
        val roles = jdbc.sql(
            """select assignment_id, role_name, super_admin_role, system_role, assignee_kind, seat_id, scope_org_unit_id, conditional, expires_at, group_ordinal
               from role_assignment_seen where tenant_id = ? and scan_job_id = ? order by role_name, assignment_id""",
        ).params(tenantId, jobId).query { rs, _ ->
            RoleAssignmentRow(
                rs.getString("assignment_id"), rs.getString("role_name"), rs.getObject("super_admin_role") as Boolean?,
                rs.getObject("system_role") as Boolean?, AssigneeKind.valueOf(rs.getString("assignee_kind")), rs.getObject("seat_id", UUID::class.java),
                rs.getString("scope_org_unit_id"), rs.getBoolean("conditional"), rs.getTimestamp("expires_at")?.toInstant(),
                rs.getObject("group_ordinal") as Int?,
            )
        }.list()
        return SecurityReadView(scan, units, verdicts, roles)
    }

    /**
     * The roles part of [jobId]'s reads alone, for Ask Radar and the hygiene view (two statements): its status, the assignments
     * and the path of each unit an assignment is scoped to. Null when the scan has no security row.
     */
    fun roles(tenantId: UUID, jobId: UUID): SecurityRolesRead? {
        val status = jdbc.sql("select roles from security_read_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId)
            .query { rs, _ -> SecurityReadStatus.valueOf(rs.getString("roles")) }.optional().orElse(null) ?: return null
        val paths = mutableMapOf<String, String>()
        val rows = jdbc.sql(
            """select r.assignment_id, r.role_name, r.super_admin_role, r.system_role, r.assignee_kind, r.seat_id, r.scope_org_unit_id,
                      r.conditional, r.expires_at, r.group_ordinal, u.path as scope_path
               from role_assignment_seen r
               left join org_unit_seen u on u.tenant_id = r.tenant_id and u.scan_job_id = r.scan_job_id and u.org_unit_id = r.scope_org_unit_id
               where r.tenant_id = ? and r.scan_job_id = ? order by r.role_name, r.assignment_id""",
        ).params(tenantId, jobId).query { rs, _ ->
            rs.getString("scope_path")?.let { paths[rs.getString("scope_org_unit_id")] = it }
            RoleAssignmentRow(
                rs.getString("assignment_id"), rs.getString("role_name"), rs.getObject("super_admin_role") as Boolean?,
                rs.getObject("system_role") as Boolean?, AssigneeKind.valueOf(rs.getString("assignee_kind")), rs.getObject("seat_id", UUID::class.java),
                rs.getString("scope_org_unit_id"), rs.getBoolean("conditional"), rs.getTimestamp("expires_at")?.toInstant(),
                rs.getObject("group_ordinal") as Int?,
            )
        }.list()
        return SecurityRolesRead(status, rows, paths)
    }

    /**
     * Spec §1.4: per protocol (`imap`, `pop`), the seats [jobId] saw using it inside the usage window, the dormancy engine's own
     * window ([snapshotDate] minus the verdict's threshold, at UTC midnight). Only when the scan read the mail-app keys
     * (`optional_signals_dropped` false): otherwise nothing, which proves nothing. [snapshotDate] is passed in, not read from
     * `scan_job.usage_snapshot_date`: the security stage runs before the scan is finished and that column is set (final review 1).
     */
    fun mailAppUse(tenantId: UUID, jobId: UUID, snapshotDate: LocalDate): Map<String, Set<UUID>> {
        val windowStart = "((?::date - dv.threshold_days)::timestamp at time zone 'UTC')"
        val rows = jdbc.sql(
            """select a.signal_key, a.seat_id from seat_activity a
               join scan_job j on j.id = a.scan_job_id and j.tenant_id = a.tenant_id
               join dormancy_verdict dv on dv.scan_job_id = a.scan_job_id and dv.tenant_id = a.tenant_id and dv.seat_id = a.seat_id
               where a.tenant_id = ? and a.scan_job_id = ? and j.optional_signals_dropped = false
                 and a.signal_key in (?, ?) and a.last_active_at >= $windowStart""",
        ).params(tenantId, jobId, IMAP_KEY, POP_KEY, snapshotDate).query { rs, _ -> rs.getString("signal_key") to rs.getObject("seat_id", UUID::class.java) }.list()
        return rows.groupBy({ if (it.first == IMAP_KEY) "imap" else "pop" }, { it.second }).mapValues { it.value.toSet() }
    }

    /** A failed scan's rows (ScanFailureWriter); the tenant's and the scan's deletes cascade on their own. */
    fun delete(tenantId: UUID, jobId: UUID) = deleteRows(jdbc, tenantId, jobId)

    private fun texts(rs: ResultSet, column: String): Set<String> =
        (rs.getArray(column)?.array as? Array<*>)?.map { it as String }?.toSet().orEmpty()

    companion object {
        /** The four tables, children first: the one list [ScanResultRepository.deleteResults] clears too (Batch 1 review 6). */
        val TABLES = listOf("role_assignment_seen", "setting_verdict", "org_unit_seen", "security_read_scan")

        fun deleteRows(jdbc: JdbcClient, tenantId: UUID, jobId: UUID) {
            TABLES.forEach { table -> jdbc.sql("delete from $table where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update() }
        }

        const val MAX_PATH = 500
        const val MAX_ROLE_NAME = 100
        const val IMAP_KEY = "gmail:timestamp_last_imap"
        const val POP_KEY = "gmail:timestamp_last_pop"

        init {
            // The keys the scan reads under these names, so a rename there cannot quietly empty the evidence here.
            require(IMAP_KEY in ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS && POP_KEY in ActivitySignalMapper.MAIL_APP_SIGNAL_KEYS)
        }
    }
}

package com.licencereclaim.persistence

import com.licencereclaim.google.AppsState
import com.licencereclaim.google.ReadState
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

/**
 * Spec 2026-11-20 §6, §7: one scan's two customer-report reads, each with its own date (ruling 439). A null band is unknown;
 * [appsTruncated]: Google listed more than the 500 apps kept.
 */
data class CustomerReportRecord(
    val bandsState: ReadState,
    val bandsReportDate: LocalDate?,
    val bandsUnavailableReason: String?,
    val usersQuotaLt50: Int?,
    val usersQuota50To80: Int?,
    val usersQuotaGe80: Int?,
    val appsState: AppsState,
    val appsReportDate: LocalDate?,
    val appsUnavailableReason: String?,
    val appsTruncated: Boolean,
) {
    companion object {
        /** Neither read ran (the stage failed as a whole): both unknown. */
        fun unread(reason: String) = CustomerReportRecord(ReadState.UNREAD, null, reason, null, null, null, AppsState.UNREAD, null, reason, false)
    }
}

/** One app Google lists: its name (null when Google gives none) and how many users granted it access. Never who. */
data class AuthorizedAppRow(val name: String?, val users: Int)

@Repository
class CustomerReportRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /** The scan row and its apps in one transaction, replacing the job's earlier ones; at most [MAX_APPS], highest count first. */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, r: CustomerReportRecord, apps: List<AuthorizedAppRow>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        delete(tenantId, jobId)
        jdbc.sql(
            """insert into customer_report_scan (scan_job_id, tenant_id, bands_state, bands_report_date, bands_unavailable_reason,
                                                 users_quota_lt50, users_quota_50_80, users_quota_ge80, apps_state, apps_report_date,
                                                 apps_unavailable_reason, apps_truncated)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        ).params(
            jobId, tenantId, r.bandsState.name, r.bandsReportDate, r.bandsUnavailableReason, r.usersQuotaLt50, r.usersQuota50To80,
            r.usersQuotaGe80, r.appsState.name, r.appsReportDate, r.appsUnavailableReason, r.appsTruncated,
        ).update()
        val rows = apps.sortedByDescending { it.users }.take(MAX_APPS)
        if (rows.isEmpty()) return
        jdbcTemplate.batchUpdate(
            "insert into authorized_app (scan_job_id, app_rank, tenant_id, name, users) values (?, ?, ?, ?, ?)",
            rows.mapIndexed { i, a -> arrayOf<Any?>(jobId, i, tenantId, a.name?.take(MAX_NAME), a.users) },
        )
    }

    fun find(tenantId: UUID, jobId: UUID): CustomerReportRecord? =
        jdbc.sql("select * from customer_report_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).query { rs, _ ->
            fun int(c: String): Int? = rs.getInt(c).let { if (rs.wasNull()) null else it }
            CustomerReportRecord(
                bandsState = ReadState.valueOf(rs.getString("bands_state")),
                bandsReportDate = rs.getDate("bands_report_date")?.toLocalDate(),
                bandsUnavailableReason = rs.getString("bands_unavailable_reason"),
                usersQuotaLt50 = int("users_quota_lt50"),
                usersQuota50To80 = int("users_quota_50_80"),
                usersQuotaGe80 = int("users_quota_ge80"),
                appsState = AppsState.valueOf(rs.getString("apps_state")),
                appsReportDate = rs.getDate("apps_report_date")?.toLocalDate(),
                appsUnavailableReason = rs.getString("apps_unavailable_reason"),
                appsTruncated = rs.getBoolean("apps_truncated"),
            )
        }.optional().orElse(null)

    /** Highest user count first, as stored. */
    fun apps(tenantId: UUID, jobId: UUID): List<AuthorizedAppRow> =
        jdbc.sql("select name, users from authorized_app where tenant_id = ? and scan_job_id = ? order by app_rank")
            .params(tenantId, jobId).query { rs, _ -> AuthorizedAppRow(rs.getString("name"), rs.getInt("users")) }.list()

    fun delete(tenantId: UUID, jobId: UUID) {
        jdbc.sql("delete from authorized_app where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from customer_report_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
    }

    companion object {
        const val MAX_APPS = 500
        const val MAX_NAME = 200
    }
}

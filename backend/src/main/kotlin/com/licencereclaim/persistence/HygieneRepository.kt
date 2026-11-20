package com.licencereclaim.persistence

import com.licencereclaim.hygiene.PasswordStrength
import com.licencereclaim.hygiene.SeatHygiene
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.LocalDate
import java.util.UUID

/** [strengthRead]: spec 2026-11-20 §1.2, whether the report asked the strength keys; null on scans before V44, false when Google refused them. */
data class HygieneScanRecord(val fetched: Boolean, val unavailableReason: String?, val reportDate: LocalDate?, val strengthRead: Boolean? = null)

@Repository
class HygieneRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /** Scan row and every seat in one transaction, replacing anything stored for this job --
     *  only while the job is in flight, under its row lock (audit 2026-10-10, finding 5). */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: HygieneScanRecord, seats: List<SeatHygiene>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        delete(tenantId, jobId)
        jdbc.sql(
            """insert into hygiene_scan (scan_job_id, tenant_id, fetched, unavailable_reason, report_date, strength_read)
               values (?, ?, ?, ?, ?, ?)""",
        ).params(jobId, tenantId, scan.fetched, scan.unavailableReason, scan.reportDate, scan.strengthRead).update()
        if (seats.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into seat_hygiene (scan_job_id, seat_id, tenant_id, in_report, two_sv_enrolled,
                                         two_sv_enforced, admin_roles, authorized_apps, password_strength,
                                         password_length_compliance, less_secure_apps_allowed, suspended, archived,
                                         is_admin, super_admin, last_sign_in_at, two_sv_protected, passkeys_enrolled,
                                         security_keys)
               values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            seats.map { s ->
                arrayOf<Any?>(
                    jobId, s.seatId, tenantId, s.inReport, s.twoSvEnrolled, s.twoSvEnforced, s.adminRoles,
                    s.authorizedApps, s.passwordStrengthRaw, s.passwordLengthComplianceRaw, s.lessSecureAppsAllowed,
                    s.suspended, s.archived, s.admin, s.superAdmin, s.lastSignInAt?.let(Timestamp::from),
                    s.twoSvProtected, s.passkeysEnrolled, s.securityKeys,
                )
            },
        )
    }

    fun scan(tenantId: UUID, jobId: UUID): HygieneScanRecord? =
        jdbc.sql("select fetched, unavailable_reason, report_date, strength_read from hygiene_scan where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId)
            .query { rs, _ ->
                HygieneScanRecord(
                    rs.getBoolean("fetched"), rs.getString("unavailable_reason"), rs.getDate("report_date")?.toLocalDate(),
                    rs.getBoolean("strength_read").let { if (rs.wasNull()) null else it },
                )
            }
            .optional().orElse(null)

    fun seats(tenantId: UUID, jobId: UUID): List<SeatHygiene> =
        jdbc.sql("select * from seat_hygiene where tenant_id = ? and scan_job_id = ? order by seat_id")
            .params(tenantId, jobId)
            .query { rs, _ -> map(rs) }
            .list()

    fun delete(tenantId: UUID, jobId: UUID) {
        jdbc.sql("delete from seat_hygiene where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from hygiene_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
    }

    private fun map(rs: ResultSet): SeatHygiene {
        fun bool(c: String): Boolean? = rs.getBoolean(c).let { if (rs.wasNull()) null else it }
        fun int(c: String): Int? = rs.getInt(c).let { if (rs.wasNull()) null else it }
        val strength = rs.getString("password_strength")
        val length = rs.getString("password_length_compliance")
        val adminRoles = int("admin_roles")
        return SeatHygiene(
            seatId = rs.getObject("seat_id", UUID::class.java),
            inReport = rs.getBoolean("in_report"),
            twoSvEnrolled = bool("two_sv_enrolled"),
            twoSvEnforced = bool("two_sv_enforced"),
            adminRoles = adminRoles,
            authorizedApps = int("authorized_apps"),
            // Re-interpreted from Google's verbatim label, the same way the engine did.
            passwordStrength = PasswordStrength.entries.firstOrNull { it.name == strength?.trim()?.uppercase() },
            passwordStrengthRaw = strength,
            passwordLengthCompliant = when (length?.trim()?.uppercase()) {
                "COMPLIANT" -> true
                "NON_COMPLIANT" -> false
                else -> null
            },
            passwordLengthComplianceRaw = length,
            lessSecureAppsAllowed = bool("less_secure_apps_allowed"),
            suspended = rs.getBoolean("suspended"),
            archived = rs.getBoolean("archived"),
            // Null before V23 (and when neither source said): the report's role count, as the engine had it.
            admin = bool("is_admin") ?: adminRoles?.let { it > 0 },
            superAdmin = bool("super_admin"),
            lastSignInAt = rs.getTimestamp("last_sign_in_at")?.toInstant(),
            twoSvProtected = bool("two_sv_protected"),
            passkeysEnrolled = int("passkeys_enrolled"),
            securityKeys = int("security_keys"),
        )
    }
}

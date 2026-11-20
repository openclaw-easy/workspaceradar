package com.licencereclaim.persistence

import com.licencereclaim.google.RecoveryState
import com.licencereclaim.google.SignInState
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * Spec 2026-11-20 §1.2, §2.2: one scan's read of its admin accounts. [fetched] false: the stage failed as a whole, so every
 * admin is unknown. The over-cap counts are the admins and super admins the scan did not ask about (unknown, never "not set").
 */
data class AdminAccountScanRecord(
    val fetched: Boolean,
    val unavailableReason: String?,
    val adminsOverCap: Int = 0,
    val superAdminsOverCap: Int = 0,
)

/**
 * One admin seat as a scan asked about it. A null state is "not asked" (over the cap, or not that kind of admin). Methods and
 * [phoneCodeAt] are kept only with [SignInState.READ] or [SignInState.PARTIAL]; the recovery booleans only with
 * [RecoveryState.READ], and they say whether a value is set, never what it is.
 */
data class AdminAccountFact(
    val seatId: UUID,
    val signInState: SignInState?,
    val signInMethods: List<String>,
    val phoneCodeAt: Instant?,
    val recoveryState: RecoveryState?,
    val recoveryEmailSet: Boolean?,
    val recoveryPhoneSet: Boolean?,
)

@Repository
class AdminAccountRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /** The scan row and every fact in one transaction, replacing the job's earlier ones; nothing behind a job no longer in flight. */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: AdminAccountScanRecord, facts: List<AdminAccountFact>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        delete(tenantId, jobId)
        jdbc.sql(
            """insert into admin_account_scan (scan_job_id, tenant_id, fetched, unavailable_reason, admins_over_cap, super_admins_over_cap)
               values (?, ?, ?, ?, ?, ?)""",
        ).params(jobId, tenantId, scan.fetched, scan.unavailableReason, scan.adminsOverCap, scan.superAdminsOverCap).update()
        val rows = facts.distinctBy { it.seatId }
        if (rows.isEmpty()) return
        jdbcTemplate.batchUpdate(
            """insert into admin_account_fact (scan_job_id, seat_id, tenant_id, sign_in_state, sign_in_methods, phone_code_at,
                                               recovery_state, recovery_email_set, recovery_phone_set)
               values (?, ?, ?, ?, ?::text[], ?, ?, ?, ?)""",
            rows.map { f ->
                val signInKept = f.signInState == SignInState.READ || f.signInState == SignInState.PARTIAL
                val recoveryKept = f.recoveryState == RecoveryState.READ
                arrayOf<Any?>(
                    jobId, f.seatId, tenantId, f.signInState?.name,
                    (if (signInKept) f.signInMethods.distinct().sorted() else emptyList()).toTypedArray(),
                    f.phoneCodeAt?.takeIf { signInKept }?.let(Timestamp::from),
                    f.recoveryState?.name, f.recoveryEmailSet.takeIf { recoveryKept }, f.recoveryPhoneSet.takeIf { recoveryKept },
                )
            },
        )
    }

    fun scan(tenantId: UUID, jobId: UUID): AdminAccountScanRecord? =
        jdbc.sql(
            """select fetched, unavailable_reason, admins_over_cap, super_admins_over_cap from admin_account_scan
               where tenant_id = ? and scan_job_id = ?""",
        ).params(tenantId, jobId).query { rs, _ ->
            AdminAccountScanRecord(rs.getBoolean("fetched"), rs.getString("unavailable_reason"), rs.getInt("admins_over_cap"), rs.getInt("super_admins_over_cap"))
        }.optional().orElse(null)

    fun facts(tenantId: UUID, jobId: UUID): Map<UUID, AdminAccountFact> =
        jdbc.sql("select * from admin_account_fact where tenant_id = ? and scan_job_id = ? order by seat_id")
            .params(tenantId, jobId).query { rs, _ -> map(rs) }.list().associateBy { it.seatId }

    fun delete(tenantId: UUID, jobId: UUID) {
        jdbc.sql("delete from admin_account_fact where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from admin_account_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
    }

    private fun map(rs: ResultSet): AdminAccountFact {
        fun bool(c: String): Boolean? = rs.getBoolean(c).let { if (rs.wasNull()) null else it }
        return AdminAccountFact(
            seatId = rs.getObject("seat_id", UUID::class.java),
            signInState = rs.getString("sign_in_state")?.let(SignInState::valueOf),
            signInMethods = (rs.getArray("sign_in_methods")?.array as? Array<*>)?.map { it as String }.orEmpty(),
            phoneCodeAt = rs.getTimestamp("phone_code_at")?.toInstant(),
            recoveryState = rs.getString("recovery_state")?.let(RecoveryState::valueOf),
            recoveryEmailSet = bool("recovery_email_set"),
            recoveryPhoneSet = bool("recovery_phone_set"),
        )
    }
}

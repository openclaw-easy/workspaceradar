package com.licencereclaim.persistence

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class ForwardingScanRecord(
    val fetched: Boolean,
    val unavailableReason: String?,
    val windowStart: Instant,
    val windowEnd: Instant,
)

/** One user who turned on forwarding to one outside domain, latest time in the window. */
data class ForwardingRow(val actorEmail: String, val destinationDomain: String, val turnedOnAt: Instant)

/** Mail forwarded outside the domain (feature 14): V16's two tables, scoped by tenant and scan. */
@Repository
class ForwardingRepository(private val jdbc: JdbcClient) {

    /** The scan row and every forwarding row in one transaction, replacing anything for this job --
     *  only while the job is in flight, under its row lock (audit 2026-10-10, finding 5). */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, scan: ForwardingScanRecord, rows: List<ForwardingRow>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        jdbc.sql("delete from mail_forwarding where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql("delete from forwarding_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql(
            """insert into forwarding_scan (scan_job_id, tenant_id, fetched, unavailable_reason, window_start, window_end)
               values (?, ?, ?, ?, ?, ?)""",
        ).params(jobId, tenantId, scan.fetched, scan.unavailableReason, Timestamp.from(scan.windowStart), Timestamp.from(scan.windowEnd)).update()
        rows.forEach { r ->
            jdbc.sql(
                """insert into mail_forwarding (scan_job_id, tenant_id, actor_email, destination_domain, turned_on_at)
                   values (?, ?, ?, ?, ?)""",
            ).params(jobId, tenantId, r.actorEmail, r.destinationDomain, Timestamp.from(r.turnedOnAt)).update()
        }
    }

    fun scan(tenantId: UUID, jobId: UUID): ForwardingScanRecord? =
        jdbc.sql("select fetched, unavailable_reason, window_start, window_end from forwarding_scan where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId)
            .query { rs, _ ->
                ForwardingScanRecord(
                    rs.getBoolean("fetched"), rs.getString("unavailable_reason"),
                    rs.getTimestamp("window_start").toInstant(), rs.getTimestamp("window_end").toInstant(),
                )
            }
            .optional().orElse(null)

    fun rows(tenantId: UUID, jobId: UUID): List<ForwardingRow> =
        jdbc.sql(
            """select actor_email, destination_domain, turned_on_at from mail_forwarding
               where tenant_id = ? and scan_job_id = ? order by turned_on_at desc, actor_email""",
        ).params(tenantId, jobId)
            .query { rs, _ -> ForwardingRow(rs.getString("actor_email"), rs.getString("destination_domain"), rs.getTimestamp("turned_on_at").toInstant()) }
            .list()
}

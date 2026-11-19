package com.licencereclaim.persistence

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Date
import java.time.LocalDate
import java.util.UUID

/** `seat_leaver_storage`: a row is a figure Google gave. A seat with no row is unknown, never zero. */
@Repository
class LeaverStorageRepository(private val jdbc: JdbcClient, private val jdbcTemplate: JdbcTemplate) {

    /** Replaces what this job stored, only while it is in flight, under its row lock (audit 2026-10-10, finding 5). */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, reportDate: LocalDate, usedMbBySeat: Map<UUID, Long>) {
        jdbc.lockJobInFlight(tenantId, jobId)
        jdbc.sql("delete from seat_leaver_storage where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        if (usedMbBySeat.isEmpty()) return
        jdbcTemplate.batchUpdate(
            "insert into seat_leaver_storage (scan_job_id, seat_id, tenant_id, used_mb, report_date) values (?, ?, ?, ?, ?)",
            usedMbBySeat.map { (seat, mb) -> arrayOf<Any?>(jobId, seat, tenantId, mb, Date.valueOf(reportDate)) },
        )
    }

    fun usedMbBySeat(tenantId: UUID, jobId: UUID): Map<UUID, Long> =
        jdbc.sql("select seat_id, used_mb from seat_leaver_storage where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId)
            .query { rs, _ -> rs.getObject("seat_id", UUID::class.java) to rs.getLong("used_mb") }
            .list().toMap()

    /** The usage report date [jobId]'s leaver storage figures were read from; null when it stored none. */
    fun reportDate(tenantId: UUID, jobId: UUID): LocalDate? =
        jdbc.sql("select max(report_date) from seat_leaver_storage where tenant_id = ? and scan_job_id = ?")
            .params(tenantId, jobId).query { rs, _ -> rs.getDate(1)?.toLocalDate() }.single()
}

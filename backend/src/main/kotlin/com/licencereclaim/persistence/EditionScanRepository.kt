package com.licencereclaim.persistence

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

/** What one scan measured for the edition check (feature 15): domain-level totals only. */
data class EditionScanRecord(
    val storageFetched: Boolean,
    val storageReportDate: LocalDate?,
    val usedMb: Long?,
    val totalMb: Long?,
    val storageUnavailableReason: String?,
    val vaultUsed: Boolean?,
)

@Repository
class EditionScanRepository(private val jdbc: JdbcClient) {

    /** Replaces this job's row, only while the job is in flight and under its row lock (audit
     *  2026-10-10, finding 5) -- one transaction, so the lock holds until the insert commits. */
    @Transactional
    fun save(tenantId: UUID, jobId: UUID, r: EditionScanRecord) {
        jdbc.lockJobInFlight(tenantId, jobId)
        jdbc.sql("delete from edition_scan where tenant_id = ? and scan_job_id = ?").params(tenantId, jobId).update()
        jdbc.sql(
            """insert into edition_scan (scan_job_id, tenant_id, storage_fetched, storage_report_date, used_mb, total_mb,
                                         storage_unavailable_reason, vault_used)
               values (?, ?, ?, ?, ?, ?, ?, ?)""",
        ).params(jobId, tenantId, r.storageFetched, r.storageReportDate, r.usedMb, r.totalMb, r.storageUnavailableReason, r.vaultUsed).update()
    }

    fun find(tenantId: UUID, jobId: UUID): EditionScanRecord? =
        jdbc.sql(
            """select storage_fetched, storage_report_date, used_mb, total_mb, storage_unavailable_reason, vault_used
               from edition_scan where tenant_id = ? and scan_job_id = ?""",
        ).params(tenantId, jobId).query { rs, _ ->
            fun long(c: String) = rs.getLong(c).let { if (rs.wasNull()) null else it }
            EditionScanRecord(
                storageFetched = rs.getBoolean("storage_fetched"),
                storageReportDate = rs.getDate("storage_report_date")?.toLocalDate(),
                usedMb = long("used_mb"),
                totalMb = long("total_mb"),
                storageUnavailableReason = rs.getString("storage_unavailable_reason"),
                vaultUsed = rs.getBoolean("vault_used").let { if (rs.wasNull()) null else it },
            )
        }.optional().orElse(null)
}

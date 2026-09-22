package com.licencereclaim.persistence

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.LocalDate
import java.util.UUID

enum class ScanStatus { QUEUED, ROSTER_READY, COMPLETE, PARTIAL, FAILED }

data class ScanJob(
    val id: UUID,
    val tenantId: UUID,
    val status: ScanStatus,
    val usageSnapshotDate: LocalDate?,
    val thresholdDays: Int,
    val errorCode: String?,
    /**
     * Stage-1 roster figures, written once by [markRosterReady] -- the COMMITTED spend
     * across every priced licence on the roster right now, not a saving. Null until the
     * roster stage completes. `savings_line` is never a source for these; it holds only
     * dormant seats' reclaimable licences, written solely by stage 2.
     */
    val seatCount: Int?,
    val committedMonthlyMinor: Long?,
    val unpricedSeatCount: Int?,
)

/**
 * One row per scan run. Unlike [SeatRepository], a job's id is not deterministic -- every
 * scan is a distinct row, which is what lets Task 14/15 read back a specific run's results.
 */
@Repository
class ScanJobRepository(private val jdbc: JdbcClient) {

    fun create(tenantId: UUID, thresholdDays: Int): ScanJob {
        val id = UUID.randomUUID()
        jdbc.sql(
            """insert into scan_job (id, tenant_id, status, threshold_days)
               values (?, ?, ?, ?)""",
        ).params(id, tenantId, ScanStatus.QUEUED.name, thresholdDays).update()
        return find(tenantId, id)!!
    }

    fun find(tenantId: UUID, jobId: UUID): ScanJob? =
        jdbc.sql("$SELECT where tenant_id = ? and id = ?")
            .params(tenantId, jobId).query(::map).optional().orElse(null)

    fun latest(tenantId: UUID): ScanJob? =
        jdbc.sql("$SELECT where tenant_id = ? order by started_at desc limit 1")
            .param(tenantId).query(::map).optional().orElse(null)

    /**
     * All status mutations are tenant-scoped in the UPDATE itself, and check the
     * affected-row count -- a caller that passes a [jobId] it has not proven belongs to
     * [tenantId] must fail loudly, not silently do nothing to another tenant's row.
     *
     * Status and the roster figures land in the same UPDATE, so a reader can never observe
     * `ROSTER_READY` without [seatCount]/[committedMonthlyMinor]/[unpricedSeatCount] already
     * populated alongside it.
     */
    fun markRosterReady(tenantId: UUID, jobId: UUID, seatCount: Int, committedMonthlyMinor: Long, unpricedSeatCount: Int) {
        val updated = jdbc.sql(
            """update scan_job set status = ?, roster_ready_at = now(),
                                   seat_count = ?, committed_monthly_minor = ?, unpriced_seat_count = ?
               where id = ? and tenant_id = ?""",
        ).params(
            ScanStatus.ROSTER_READY.name, seatCount, committedMonthlyMinor, unpricedSeatCount, jobId, tenantId,
        ).update()
        require(updated == 1) { "scan job $jobId does not belong to tenant $tenantId" }
    }

    fun markFinished(tenantId: UUID, jobId: UUID, status: ScanStatus, snapshotDate: LocalDate?) {
        val updated = jdbc.sql(
            """update scan_job set status = ?, usage_snapshot_date = ?, finished_at = now()
               where id = ? and tenant_id = ?""",
        ).params(status.name, snapshotDate, jobId, tenantId).update()
        require(updated == 1) { "scan job $jobId does not belong to tenant $tenantId" }
    }

    fun markFailed(tenantId: UUID, jobId: UUID, errorCode: String, detail: String?) {
        val updated = jdbc.sql(
            """update scan_job set status = ?, error_code = ?, error_detail = ?, finished_at = now()
               where id = ? and tenant_id = ?""",
        ).params(ScanStatus.FAILED.name, errorCode, detail, jobId, tenantId).update()
        require(updated == 1) { "scan job $jobId does not belong to tenant $tenantId" }
    }

    private fun map(rs: java.sql.ResultSet, @Suppress("UNUSED_PARAMETER") rowNum: Int) = ScanJob(
        id = rs.getObject("id", UUID::class.java),
        tenantId = rs.getObject("tenant_id", UUID::class.java),
        status = ScanStatus.valueOf(rs.getString("status")),
        usageSnapshotDate = rs.getDate("usage_snapshot_date")?.toLocalDate(),
        thresholdDays = rs.getInt("threshold_days"),
        errorCode = rs.getString("error_code"),
        seatCount = rs.getInt("seat_count").let { if (rs.wasNull()) null else it },
        committedMonthlyMinor = rs.getLong("committed_monthly_minor").let { if (rs.wasNull()) null else it },
        unpricedSeatCount = rs.getInt("unpriced_seat_count").let { if (rs.wasNull()) null else it },
    )

    private companion object {
        const val SELECT = """select id, tenant_id, status, usage_snapshot_date,
                                     threshold_days, error_code,
                                     seat_count, committed_monthly_minor, unpriced_seat_count
                              from scan_job"""
    }
}

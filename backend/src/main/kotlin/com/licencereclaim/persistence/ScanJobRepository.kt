package com.licencereclaim.persistence

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

enum class ScanStatus { QUEUED, ROSTER_READY, COMPLETE, PARTIAL, FAILED }

/**
 * A caller supplied a job id that does not belong to the tenant it supplied alongside it.
 * Thrown by [ScanJobRepository]'s mutators, which are the layer that knows the mismatch
 * happened -- mapped to 404 (not 403) at the API boundary
 * ([com.licencereclaim.api.ApiExceptionHandler]) so a response never confirms the id exists
 * under another tenant.
 *
 * Deliberately a plain [RuntimeException], not an [IllegalArgumentException]: this is an
 * authorization outcome, not a malformed request, and the two must stay distinguishable by
 * *type* at the API boundary rather than by matching a string against the exception's message
 * -- a coupling that a later, entirely reasonable-looking rewording of that message would
 * silently break, turning a cross-tenant mutation into a leaking 400 instead of a 404 with no
 * test going red to catch it.
 */
class TenantMismatchException(val jobId: UUID, val tenantId: UUID) :
    RuntimeException("scan job $jobId does not belong to tenant $tenantId")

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
     * [tenantId] must fail loudly, not silently do nothing to another tenant's row. See
     * [TenantMismatchException]'s KDoc for why that failure is a distinct exception type
     * rather than an [IllegalArgumentException] with a matched message.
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
        if (updated != 1) throw TenantMismatchException(jobId, tenantId)
    }

    fun markFinished(tenantId: UUID, jobId: UUID, status: ScanStatus, snapshotDate: LocalDate?) {
        val updated = jdbc.sql(
            """update scan_job set status = ?, usage_snapshot_date = ?, finished_at = now()
               where id = ? and tenant_id = ?""",
        ).params(status.name, snapshotDate, jobId, tenantId).update()
        if (updated != 1) throw TenantMismatchException(jobId, tenantId)
    }

    /**
     * Jobs stranded in a non-terminal status ([ScanStatus.QUEUED] or
     * [ScanStatus.ROSTER_READY]) whose `started_at` is older than [olderThan] -- see
     * [com.licencereclaim.scan.StaleJobReaper], item 9 of the batch-2 fix wave. Every failure
     * path inside [com.licencereclaim.scan.ScanOrchestrator.runPipeline] is guarded, but a
     * JVM restart, a deploy, or a genuinely hung Google call has no code path there to run at
     * all -- this is the sweep that gives such a job a terminal status instead of leaving a
     * caller polling it forever.
     */
    fun staleJobs(olderThan: Instant): List<ScanJob> =
        jdbc.sql("$SELECT where status in (?, ?) and started_at < ?")
            .params(ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name, Timestamp.from(olderThan))
            .query(::map).list()

    /**
     * Test support only -- same shape as [EvidenceRepository.backdate]: ages a job's
     * `started_at` so [StaleJobReaper][com.licencereclaim.scan.StaleJobReaper] tests can
     * exercise the 30-minute staleness boundary without actually waiting 30 minutes.
     * `internal` rather than public: nothing in the running product should ever backdate a
     * job's own start time.
     */
    internal fun backdateStartedAt(jobId: UUID, startedAt: Instant) {
        jdbc.sql("update scan_job set started_at = ? where id = ?")
            .params(Timestamp.from(startedAt), jobId).update()
    }

    fun markFailed(tenantId: UUID, jobId: UUID, errorCode: String, detail: String?) {
        val updated = jdbc.sql(
            """update scan_job set status = ?, error_code = ?, error_detail = ?, finished_at = now()
               where id = ? and tenant_id = ?""",
        ).params(ScanStatus.FAILED.name, errorCode, detail, jobId, tenantId).update()
        if (updated != 1) throw TenantMismatchException(jobId, tenantId)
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

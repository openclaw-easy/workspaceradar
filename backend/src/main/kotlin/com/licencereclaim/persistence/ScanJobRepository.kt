package com.licencereclaim.persistence

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Date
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
    /**
     * The facts [com.licencereclaim.scan.ReclamationCalculator.calculate] actually computed
     * for this job -- every date it intended to sample, and every one of those it actually
     * fetched. Written once by
     * [com.licencereclaim.persistence.ScanResultRepository.saveSampleDates], called from
     * [com.licencereclaim.persistence.ScanResultRepository.saveScanResults] in the same
     * transaction as the verdicts they describe (Task 19 fix round 3 -- an earlier round wrote
     * these from a separate, later `ScanJobRepository` mutator, which left a window where a
     * request could observe committed verdicts sitting behind still-null date columns; see
     * `saveScanResults`'s own KDoc). Null until then -- QUEUED/ROSTER_READY, a job that never
     * reached stage 2, or (Task 15) a job stage 2 failed on, whose result rows were deleted.
     *
     * `GET /api/v1/seats/{id}/signals` ([com.licencereclaim.api.SeatController.signalsForSeat])
     * reads these instead of re-deriving [sampledDates] from
     * [com.licencereclaim.scan.ReclamationCalculator.sampleDates] (which only stays correct
     * for a historical job as long as that formula never changes) or inferring [fetchedDates]
     * from `seat_activity` row presence (which is wrong for a seat a fetched report simply
     * said nothing about). For a job scanned before this column existed, both are null and
     * that endpoint falls back to the old derive/infer behaviour -- an honest limit worth
     * naming directly: for such a job, "never checked" and "checked but this report said
     * nothing about this seat" are genuinely indistinguishable from the persisted data alone,
     * not merely unlabelled. See that handler's own KDoc.
     */
    val sampledDates: List<LocalDate>?,
    val fetchedDates: List<LocalDate>?,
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
     *
     * Fix-wave regression 2: the UPDATE is now also predicated on the row still being
     * [ScanStatus.QUEUED] -- the only status roster completion can legitimately transition
     * from. Without this, [com.licencereclaim.scan.StaleJobReaper] reaping a job to `FAILED`
     * moments before a genuinely-still-running [com.licencereclaim.scan.RosterStage] finishes
     * would have this call silently resurrect it back to `ROSTER_READY`, the same shape of bug
     * [markFinished] had. See [requireTransitionOrIgnore] for what a lost race then does.
     */
    fun markRosterReady(tenantId: UUID, jobId: UUID, seatCount: Int, committedMonthlyMinor: Long, unpricedSeatCount: Int) {
        val updated = jdbc.sql(
            """update scan_job set status = ?, roster_ready_at = now(),
                                   seat_count = ?, committed_monthly_minor = ?, unpriced_seat_count = ?
               where id = ? and tenant_id = ? and status = ?""",
        ).params(
            ScanStatus.ROSTER_READY.name, seatCount, committedMonthlyMinor, unpricedSeatCount,
            jobId, tenantId, ScanStatus.QUEUED.name,
        ).update()
        requireTransitionOrIgnore(tenantId, jobId, updated)
    }

    /**
     * Fix-wave regression 2: before this fix, this UPDATE was unconditional on the row's
     * current status, so [com.licencereclaim.scan.StaleJobReaper] reaping a job to
     * `FAILED`/`SCAN_ABANDONED` -- entirely legitimately, because it really had been stuck
     * past the staleness threshold -- did not stop the pipeline that had, in fact, finally
     * started making progress from calling this method afterwards and silently flipping the
     * row straight back to `COMPLETE` (or `PARTIAL`), with the dormancy verdicts and savings
     * lines the reaper had already deleted never re-created. That is a `COMPLETE` job serving
     * `{minorUnits: 0}` -- the exact failure item 5 of this batch existed to prevent,
     * reintroduced by item 9 of the same batch. The UPDATE now only applies from
     * [ScanStatus.QUEUED] or [ScanStatus.ROSTER_READY] -- the only statuses a live pipeline
     * can legitimately be finishing from -- so a job the reaper already moved to `FAILED`
     * cannot be overwritten by a late-arriving `markFinished` call.
     */
    fun markFinished(tenantId: UUID, jobId: UUID, status: ScanStatus, snapshotDate: LocalDate?) {
        val updated = jdbc.sql(
            """update scan_job set status = ?, usage_snapshot_date = ?, finished_at = now()
               where id = ? and tenant_id = ? and status in (?, ?)""",
        ).params(
            status.name, snapshotDate, jobId, tenantId, ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name,
        ).update()
        requireTransitionOrIgnore(tenantId, jobId, updated)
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

    /**
     * Fix-wave regression 2: same predicate, same reason as [markFinished] -- but here it cuts
     * both ways. It stops [com.licencereclaim.scan.ScanOrchestrator]'s own failure path from
     * clobbering a job the reaper (or the live pipeline itself) already moved to a terminal
     * status, AND -- the more dangerous direction -- it stops [com.licencereclaim.scan.StaleJobReaper]
     * itself from reaping a job that raced to genuinely finish (`COMPLETE`/`PARTIAL`) between
     * [staleJobs] listing it and this UPDATE running: without the predicate, the reaper could
     * flip an honestly-completed job to `FAILED`, which is worse than the regression this fix
     * exists for -- destroying a correct result rather than merely failing to protect one.
     */
    fun markFailed(tenantId: UUID, jobId: UUID, errorCode: String, detail: String?) {
        val updated = jdbc.sql(
            """update scan_job set status = ?, error_code = ?, error_detail = ?, finished_at = now()
               where id = ? and tenant_id = ? and status in (?, ?)""",
        ).params(
            ScanStatus.FAILED.name, errorCode, detail, jobId, tenantId, ScanStatus.QUEUED.name, ScanStatus.ROSTER_READY.name,
        ).update()
        requireTransitionOrIgnore(tenantId, jobId, updated)
    }

    /**
     * Shared tail for every status-transitioning method above. [updated] is the row count the
     * UPDATE actually touched -- already predicated on the row starting from the status the
     * transition expects. Zero rows updated is ambiguous by itself: either [jobId] genuinely
     * does not belong to [tenantId] at all (the original [TenantMismatchException] case), or
     * it does, but something else already moved it out of the expected starting status first
     * (lost a race -- [com.licencereclaim.scan.StaleJobReaper] against the live pipeline, in
     * either direction).
     *
     * **Decision:** a lost race is ignored, not thrown. Only "this (tenantId, jobId) pair does
     * not exist" throws. Whichever writer won the race already recorded a status this row will
     * now permanently keep (nothing here ever transitions a terminal status back out of
     * itself); a caller that lost the race silently doing nothing is correct, since the
     * alternative -- throwing -- would turn an expected, harmless race into a loud failure
     * that would itself need to be swallowed by every caller (see
     * [com.licencereclaim.scan.ScanOrchestrator.runPipeline], which has no code path today
     * that could sensibly react to "my own status update was declined").
     */
    private fun requireTransitionOrIgnore(tenantId: UUID, jobId: UUID, updated: Int) {
        if (updated == 1) return
        if (find(tenantId, jobId) == null) throw TenantMismatchException(jobId, tenantId)
        // else: the row exists under this tenant but already left the expected starting
        // status -- a lost race, ignored by design (see this method's KDoc).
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
        sampledDates = readDateArray(rs, "sampled_dates"),
        fetchedDates = readDateArray(rs, "fetched_dates"),
    )

    /** Reads a nullable Postgres `date[]` column back as `List<LocalDate>?` -- null exactly
     *  when the column itself is null (see [ScanJob.sampledDates]/[ScanJob.fetchedDates]'s own
     *  KDoc for when that is). [java.sql.Array.getArray] hands back `Array<java.sql.Date>` for
     *  a `date[]` column, mirroring [Date.valueOf] used to write it in
     *  [com.licencereclaim.persistence.ScanResultRepository.saveSampleDates]. */
    private fun readDateArray(rs: java.sql.ResultSet, column: String): List<LocalDate>? {
        val array = rs.getArray(column) ?: return null
        @Suppress("UNCHECKED_CAST")
        val elements = array.array as Array<Date>
        return elements.map { it.toLocalDate() }
    }

    private companion object {
        const val SELECT = """select id, tenant_id, status, usage_snapshot_date,
                                     threshold_days, error_code,
                                     seat_count, committed_monthly_minor, unpriced_seat_count,
                                     sampled_dates, fetched_dates
                              from scan_job"""
    }
}
